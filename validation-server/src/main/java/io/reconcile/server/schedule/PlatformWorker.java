package io.reconcile.server.schedule;

import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.support.Json;
import io.reconcile.engine.RuleEngine;
import io.reconcile.engine.spi.RuleExecutor;
import io.reconcile.server.monitoring.PlatformMetrics.WorkEvent;
import io.reconcile.server.service.ValidationService;
import io.reconcile.store.Database;
import io.reconcile.store.queue.DurableQueue;
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.*;

/** 平台异步调度器。按到期索引领取任务，执行规则或可选远程调用，使用租约和回报摘要保障重试幂等。 */
public final class PlatformWorker implements AutoCloseable {
  /** 可选的 ROCKETMQ 调度发送适配器；MYSQL 模式下为空，不连接消息系统。 */
  private final PlatformScheduleTransport scheduleTransport;
  /** ROCKETMQ 待发事件转发线程，与规则执行、MySQL 到期检查独立。 */
  private final ScheduledExecutorService outbound = Executors.newSingleThreadScheduledExecutor();
  /** 平台或远程执行服务实例，通过容器注入，统一处理权限和状态变更。 */
  private final ValidationService service;
  /** 带租约和幂等键的持久任务队列，数据提交与任务登记同事务。 */
  private final DurableQueue queue;
  /** 执行器类型到调度适配的注册表；内置/脚本/扩展由平台保留。 */
  private final Map<ExecutorType, TaskDispatcher> dispatchers = new ConcurrentHashMap<>();
  /** 定期领取持久校验任务的调度线程，不在数据库锁内执行规则。 */
  private final ScheduledExecutorService dispatchScheduler =
      Executors.newSingleThreadScheduledExecutor();
  /** 到期任务调度线程，仅处理到期索引候选。 */
  private final ScheduledExecutorService deadlines = Executors.newSingleThreadScheduledExecutor();
  /** 此 Worker 独占的有界执行池；多租户装配为每个租户创建独立 Worker。 */
  private final ExecutorService executions;
  /** 执行容量限制或队列容量；用来控制同时处理数，避免无界积压。 */
  private final Semaphore capacity;
  /** 平台统一规则引擎，执行内置、脚本及可信平台扩展。 */
  private final RuleEngine engine;
  /** 启动前装配的不可变重试预算，普通Spring手工创建可使用默认值。 */
  private WorkRetryPolicy retryPolicy = WorkRetryPolicy.DEFAULT;
  /** 仅允许启动调度前设置策略，避免运行中改变重试轮次语义。 */
  private boolean started;
  /** 停止后禁止手工入口再次创建线程池或启动调度。 */
  private volatile boolean closed;
  /** 复制后的部署配置，仅启动前允许装配。 */
  private WorkSchedulingOptions scheduling = new WorkSchedulingOptions();
  /** 到期和发送分别使用独立有界通道，慢 Broker 不占用到期检查线程。 */
  private BoundedWorkLane deadlineLane, outboundLane;
  /** 心跳与清理分开调度，清理等待数据库时不阻塞租约心跳。 */
  private final ScheduledExecutorService heartbeat = Executors.newSingleThreadScheduledExecutor();
  /** 默认关闭的成功任务清理器。 */
  private final ScheduledExecutorService cleanup = Executors.newSingleThreadScheduledExecutor();
  /** 装配容量和分桶归属，普通 Spring 也可直接调用。 */
  public synchronized PlatformWorker scheduling(WorkSchedulingOptions options) {
    if (closed || started || deadlineLane != null)
      throw new IllegalStateException("Configure scheduling before worker use");
    scheduling = Objects.requireNonNull(options).snapshot();
    return this;
  }
  /** 延迟创建线程池，手工调用入口与自动调度共用配置。 */
  private synchronized void prepareLanes() {
    if (closed) throw new IllegalStateException("Worker closed");
    if (deadlineLane != null) return;
    deadlineLane =
        new BoundedWorkLane(
            queue,
            scheduling.getDeadlineThreads(),
            scheduling.getBatchSize(),
            scheduling.getLeaseMs(),
            scheduling.claimOptions());
    outboundLane =
        new BoundedWorkLane(
            queue,
            scheduling.getOutboundThreads(),
            scheduling.getBatchSize(),
            scheduling.getLeaseMs(),
            scheduling.claimOptions());
  }
  /** 持续有积压时有限地连续处理，满轮次后让出调度线程。 */
  private void drain(java.util.function.IntSupplier batch) {
    for (int i = 0;
        i < scheduling.getMaxBatchesPerPoll() && !Thread.currentThread().isInterrupted();
        i++) if (batch.getAsInt() < scheduling.getBatchSize()) return;
  }
  /** 仅清理明确保留周期外的成功工作，不删除待处理、死信、证据或比对结论。 */
  public void cleanupDone(long now) {
    if (scheduling.getDoneRetentionMs() == 0) return;
    for (String name :
        Arrays.asList(
            ValidationService.DISPATCH,
            ValidationService.DEADLINE,
            ValidationService.ROCKETMQ_OUTBOUND))
      queue.purgeDone(
          name,
          now - scheduling.getDoneRetentionMs(),
          scheduling.getCleanupBatchSize(),
          scheduling.claimOptions());
  }
  /** 设置统一有限重试策略；返回自身供普通Spring的Bean方法装配。 */
  public synchronized PlatformWorker retryPolicy(WorkRetryPolicy policy) {
    if (started) throw new IllegalStateException("Configure retry before worker start");
    retryPolicy = java.util.Objects.requireNonNull(policy);
    return this;
  }
  /** 此 Worker 固定所属租户；单租户实例为空，不能由消息内容修改。 */
  private final String tenantId;

  /** 构造PlatformWorker，固定所需依赖和运行参数；平台异步调度器。按到期索引领取任务，执行规则或可选远程调用，使用租约和回报摘要保障重试幂等。 */
  public PlatformWorker(Database db, ValidationService service) {
    this(db, service, new io.reconcile.engine.operator.RuleOperatorRegistry());
  }

  /** 将平台启动时注册的四类算子注入实际后台执行链路，不在业务 SDK 创建注册表。 */
  public PlatformWorker(
      Database db,
      ValidationService service,
      io.reconcile.engine.operator.RuleOperatorRegistry operators) {
    this(db, service, operators, null);
  }

  /** 注入平台内部消息适配器；显式选择 ROCKETMQ 却缺少适配器时立即拒绝启动。 */
  public PlatformWorker(
      Database db,
      ValidationService service,
      io.reconcile.engine.operator.RuleOperatorRegistry operators,
      PlatformScheduleTransport scheduleTransport) {
    this(db, service, operators, scheduleTransport, 4);
  }

  /** 每个租户使用独立有界工作池；线程数由部署配额明确配置。 */
  public PlatformWorker(
      Database db,
      ValidationService service,
      io.reconcile.engine.operator.RuleOperatorRegistry operators,
      PlatformScheduleTransport scheduleTransport,
      int threads) {
    this(db, service, operators, scheduleTransport, threads, null);
  }
  /** 将后台执行线程绑定可信租户，使平台扩展规则读取路由存储时也保持隔离。 */
  public PlatformWorker(
      Database db,
      ValidationService service,
      io.reconcile.engine.operator.RuleOperatorRegistry operators,
      PlatformScheduleTransport scheduleTransport,
      int threads,
      String tenantId) {
    this.tenantId = tenantId;
    if (threads < 1 || threads > 256)
      throw new IllegalArgumentException("Worker threads must be 1..256");
    this.executions =
        new ThreadPoolExecutor(
            threads, threads, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<Runnable>(threads));
    this.capacity = new Semaphore(threads);
    if (service.schedulingMode() == SchedulingMode.ROCKETMQ && scheduleTransport == null)
      throw new IllegalStateException("ROCKETMQ scheduling requires PlatformScheduleTransport");
    this.scheduleTransport = scheduleTransport;
    this.engine = new RuleEngine(operators);
    this.service = service;
    this.queue = new DurableQueue(db);
    dispatchers.put(
        ExecutorType.BUILTIN,
        task -> {
          ValidationReport r = ValidationReport.forTask(task);
          long taskStart = System.nanoTime();
          for (CheckSpec check : task.checks) {
            long checkStart = System.nanoTime();
            CheckResult result;
            try {
              result = engine.execute(task, check);
            } catch (Exception e) {
              result = CheckResult.of(check.checkId, CheckStatus.ERROR, "BUILTIN_EXECUTION_ERROR");
            } finally {
              service
                  .operationalMetrics()
                  .business()
                  .executed(task.executor.type, System.nanoTime() - checkStart);
            }
            r.checks.add(result);
          }
          r.costMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - taskStart);
          service.reportValidation("platform", r);
        });
    dispatchers.put(ExecutorType.SCRIPT, dispatchers.get(ExecutorType.BUILTIN));
    dispatchers.put(ExecutorType.EXTENSION, dispatchers.get(ExecutorType.BUILTIN));
  }

  /** 注册执行器或规则绑定；重复/保留名称拒绝，避免启动后静默覆盖。 */
  public PlatformWorker register(ExecutorType type, TaskDispatcher dispatcher) {
    if (type == ExecutorType.BUILTIN
        || type == ExecutorType.SCRIPT
        || type == ExecutorType.EXTENSION)
      throw new IllegalArgumentException("Builtin dispatcher reserved");
    dispatchers.put(type, dispatcher);
    return this;
  }

  /** 平台启动时注册可信扩展规则，使用方不需要在采集 SDK 中实现。 */
  public void registerRule(String name, RuleExecutor executor) {
    engine.register(name, executor);
  }

  /** 启动组件后台线程或 HTTP 服务，生命周期结束时需调用 close。 */
  public synchronized void start() {
    if (closed || started) throw new IllegalStateException("Worker closed or already started");
    queue.validate(scheduling.claimOptions());
    prepareLanes();
    started = true;
    heartbeat.scheduleWithFixedDelay(
        () -> {
          safe(() -> deadlineLane.renew(System.currentTimeMillis()));
          safe(() -> outboundLane.renew(System.currentTimeMillis()));
        },
        scheduling.getLeaseMs() / 3,
        scheduling.getLeaseMs() / 3,
        TimeUnit.MILLISECONDS);
    if (scheduling.getDoneRetentionMs() > 0)
      cleanup.scheduleWithFixedDelay(
          () -> safe(() -> cleanupDone(System.currentTimeMillis())),
          scheduling.getCleanupIntervalMs(),
          scheduling.getCleanupIntervalMs(),
          TimeUnit.MILLISECONDS);
    if (service.schedulingMode() == SchedulingMode.ROCKETMQ)
      outbound.scheduleWithFixedDelay(
          () -> safe(() -> drain(() -> publishBatch(System.currentTimeMillis()))),
          0,
          scheduling.getPollIntervalMs(),
          TimeUnit.MILLISECONDS);
    // 保留原队列消费，允许切换到 ROCKETMQ 后处理已登记的 MySQL 任务。
    dispatchScheduler.scheduleWithFixedDelay(
        () -> safe(() -> dispatchDue(System.currentTimeMillis())),
        0,
        scheduling.getPollIntervalMs(),
        TimeUnit.MILLISECONDS);
    deadlines.scheduleWithFixedDelay(
        () -> safe(() -> drain(() -> expireBatch(System.currentTimeMillis()))),
        0,
        scheduling.getPollIntervalMs(),
        TimeUnit.MILLISECONDS);
  }

  /** 按容量领取到期校验任务；离开数据库事务后执行，失败按租约状态重试。 */
  public synchronized void dispatchDue(long now) {
    if (closed) return;
    int free = capacity.availablePermits();
    if (free == 0 || !capacity.tryAcquire(free)) return;
    List<DurableQueue.Item> items;
    try {
      items = queue.claim(ValidationService.DISPATCH, now, free, 360000, scheduling.claimOptions());
    } catch (RuntimeException e) {
      capacity.release(free);
      throw e;
    }
    capacity.release(free - items.size());
    for (DurableQueue.Item item : items) {
      try {
        executions.execute(
            () -> {
              try {
                dispatchTask(item.taskId);
                queue.complete(item);
                service.operationalMetrics().work(WorkEvent.DISPATCH_OK);
              } catch (Exception e) {
                boolean permanent =
                    e instanceof ProtocolException
                        && ((ProtocolException) e).status < 500
                        && ((ProtocolException) e).status != 429;
                queue.retry(
                    item,
                    retryPolicy.nextAt(System.currentTimeMillis(), item.attempts),
                    e.getClass().getSimpleName(),
                    retryPolicy.exhausted(item.attempts, permanent));
                service
                    .operationalMetrics()
                    .work(
                        retryPolicy.exhausted(item.attempts, permanent)
                            ? WorkEvent.DISPATCH_DEAD
                            : WorkEvent.DISPATCH_RETRY);
              } finally {
                capacity.release();
              }
            });
      } catch (RejectedExecutionException stopped) {
        capacity.release();
      }
    }
  }

  /** 领取到期检查事件并按主键检查实例或任务，避免扫描结果主表。 */
  public void expireDue(long now) {
    expireBatch(now);
  }
  /** 并行检查一批任务；已完成项只读取轻量头信息，实际缺边才加载完整上下文。 */
  private int expireBatch(long now) {
    prepareLanes();
    return deadlineLane.runOnce(
        ValidationService.DEADLINE,
        now,
        item ->
            withTenant(
                () -> {
                  try {
                    if (item.id.startsWith("case-deadline:")) service.expireCase(item.caseId, now);
                    else service.expireTask(item.taskId, now);
                    queue.complete(item);
                    service.operationalMetrics().work(WorkEvent.DEADLINE_OK);
                  } catch (Exception e) {
                    boolean dead = retryPolicy.exhausted(item.attempts, false);
                    queue.retry(
                        item,
                        retryPolicy.nextAt(now, item.attempts),
                        e.getClass().getSimpleName(),
                        dead);
                    service
                        .operationalMetrics()
                        .work(dead ? WorkEvent.DEADLINE_DEAD : WorkEvent.DEADLINE_RETRY);
                  }
                }));
  }

  /** 领取已提交的待发事件并等待 Broker 确认；失败保留 PENDING 并退避重试。 发送成功但完成登记失败时可能重发，消费者必须容忍重复。 */
  public void publishScheduled(long now) {
    publishBatch(now);
  }
  /** 同一批内有界并发发送；成功只代表 Broker 确认，待发记录完成失败仍可能重发。 */
  private int publishBatch(long now) {
    if (service.schedulingMode() != SchedulingMode.ROCKETMQ) return 0;
    prepareLanes();
    return outboundLane.runOnce(
        ValidationService.ROCKETMQ_OUTBOUND,
        now,
        item ->
            withTenant(
                () -> {
                  try {
                    ScheduledWork work = Json.read(item.body, ScheduledWork.class);
                    work.validate();
                    scheduleTransport.publish(work);
                    queue.complete(item);
                    service.operationalMetrics().work(WorkEvent.MQ_SEND_OK);
                  } catch (Exception e) {
                    boolean dead = retryPolicy.exhausted(item.attempts, false);
                    queue.retry(
                        item,
                        retryPolicy.nextAt(System.currentTimeMillis(), item.attempts),
                        e.getClass().getSimpleName(),
                        dead);
                    service
                        .operationalMetrics()
                        .work(dead ? WorkEvent.MQ_SEND_DEAD : WorkEvent.MQ_SEND_RETRY);
                  }
                }));
  }
  /** 显式建立后台租户上下文，线程复用结束后恢复原值。 */
  private void withTenant(Runnable action) {
    if (tenantId == null) {
      action.run();
      return;
    }
    try (io.reconcile.api.security.TenantContext ignored =
        io.reconcile.api.security.TenantContext.open(tenantId)) {
      action.run();
    }
  }

  /** 经认证的消息消费者同步调用此入口；成功后才能确认消息，失败交给 Broker 重投。 到期消息提前到达抛异常，数据库仍会按真实截止时间和状态复核。 */
  public void consumeScheduled(ScheduledWork work, long now) throws Exception {
    try {
      consumeScheduledInternal(work, now);
      service.operationalMetrics().work(WorkEvent.MQ_CONSUME_OK);
    } catch (Exception failure) {
      service.operationalMetrics().work(WorkEvent.MQ_CONSUME_RETRY);
      throw failure;
    }
  }

  /** 保留消息成功后确认、失败重投的原有消费边界。 */
  private void consumeScheduledInternal(ScheduledWork work, long now) throws Exception {
    work.validate();
    if (now < work.executeAt) throw new IllegalStateException("Scheduled message arrived early");
    if (work.kind == ScheduledWork.Kind.CASE_DEADLINE) {
      service.expireCase(work.caseId, now);
    } else if (work.kind == ScheduledWork.Kind.TASK_DEADLINE) {
      service.expireTask(work.taskId, now);
    } else {
      if (!capacity.tryAcquire()) throw new ProtocolException(429, "Platform worker is busy");
      try {
        dispatchTask(work.taskId);
      } finally {
        capacity.release();
      }
    }
  }

  /** 复用平台原有规则执行链路；已完成和已过期任务不再执行，终态按报告幂等保存。 */
  private void dispatchTask(String taskId) throws Exception {
    service
        .operationalMetrics()
        .measureChecked(
            io.reconcile.server.monitoring.PlatformMetrics.Operation.DISPATCH,
            () -> dispatchTaskInternal(taskId));
  }

  /** 建立租户上下文后调用原规则链路，异常类型保持不变。 */
  private void dispatchTaskInternal(String taskId) throws Exception {
    if (tenantId == null) {
      dispatchBoundTask(taskId);
      return;
    }
    try (io.reconcile.api.security.TenantContext ignored =
        io.reconcile.api.security.TenantContext.open(tenantId)) {
      dispatchBoundTask(taskId);
    }
  }
  /** 在已建立的固定租户作用域中执行；业务输入无法重定向后台数据库。 */
  private void dispatchBoundTask(String taskId) throws Exception {
    ValidationTask task = service.task(taskId);
    if (task == null) throw new IllegalStateException("Missing task for dispatch");
    if (!service.taskFinished(task.taskId) && System.currentTimeMillis() < task.deadlineAt) {
      TaskDispatcher dispatcher = dispatchers.get(task.executor.type);
      if (dispatcher == null)
        throw new IllegalStateException("No dispatcher for " + task.executor.type);
      dispatcher.dispatch(task);
    }
  }

  /** 捕获单次后台调度错误并记录原因，避免定时线程因异常永久停止。 */
  private void safe(Runnable action) {
    try {
      action.run();
    } catch (Exception e) {
      service.operationalMetrics().work(WorkEvent.SCHEDULER_ERROR);
      Logger.getLogger(PlatformWorker.class.getName())
          .warning("Worker failed: " + e.getClass().getSimpleName());
    }
  }

  /** 停止组件拥有的线程和服务，释放资源；调用方拥有的外部连接由调用方管理。 */
  @Override
  public void close() {
    synchronized (this) {
      if (closed) return;
      closed = true;
    }
    outbound.shutdownNow();
    dispatchScheduler.shutdownNow();
    deadlines.shutdownNow();
    cleanup.shutdownNow();
    if (deadlineLane != null) deadlineLane.close();
    if (outboundLane != null) outboundLane.close();
    heartbeat.shutdownNow();
    executions.shutdownNow();
  }
}
