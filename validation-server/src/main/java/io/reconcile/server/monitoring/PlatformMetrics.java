package io.reconcile.server.monitoring;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.model.Models.Receipt;
import io.reconcile.monitoring.MonitoringBackends;
import io.reconcile.monitoring.spi.MonitoringBackend;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/** 平台进程运行指标。只操作内存计数器，抓取不查数据库、不发网络请求，不记录业务正文或业务键。 */
public final class PlatformMetrics implements AutoCloseable {
  /** 有限操作目录，禁止以场景、请求 URL 或用户输入动态创建标签。 */
  public enum Operation {
    /** 接收一侧证据。 */
    EVIDENCE,
    /** 登记应对账实例。 */
    OPEN_CASE,
    /** 接收规则报告。 */
    REPORT,
    /** 查询单个实例。 */
    QUERY_CASE,
    /** 查询单个异常。 */
    QUERY_FINDING,
    /** 保存人工处理结论。 */
    HANDLE_FINDING,
    /** 分页查询实例。 */
    RESULT_LIST,
    /** 加载完整排查详情。 */
    RESULT_DETAIL,
    /** 执行有界在线分析。 */
    RESULT_ANALYSIS,
    /** 执行一个平台校验任务，包含读取和报告提交。 */
    DISPATCH
  }
  /** 调用结果目录；SUCCESS 是本次调用成功，不表示业务结果一致。 */
  public enum Outcome {
    /** 正常完成，包括接受证据或查询成功。 */
    SUCCESS,
    /** 相同事件或相同报告重投。 */
    DUPLICATE,
    /** 重复标识携带冲突内容，或其他协议冲突。 */
    CONFLICT,
    /** 容量限制导致拒绝。 */
    BUSY,
    /** 权限、参数或不存在的资源等客户端错误。 */
    REJECTED,
    /** 平台执行或存储失败。 */
    ERROR
  }
  /** 后台投递尝试，不是去重后的业务数量。 */
  public enum WorkEvent {
    /** 数据库任务执行并登记完成。 */
    DISPATCH_OK,
    /** 任务失败后已登记重试。 */
    DISPATCH_RETRY,
    /** 任务失败后已登记死信。 */
    DISPATCH_DEAD,
    /** 到期检查完成。 */
    DEADLINE_OK,
    /** 到期检查已登记重试。 */
    DEADLINE_RETRY,
    /** 到期检查失败耗尽，登记为平台死信。 */
    DEADLINE_DEAD,
    /** 调度消息发送并登记完成。 */
    MQ_SEND_OK,
    /** 调度消息发送失败并登记重试。 */
    MQ_SEND_RETRY,
    /** 平台待发消息失败耗尽，尚未获得可靠完成记录。 */
    MQ_SEND_DEAD,
    /** 内部消息处理成功，包括幂等跳过。 */
    MQ_CONSUME_OK,
    /** 内部消息处理失败，交给 Broker 重投。 */
    MQ_CONSUME_RETRY,
    /** 业务通知获得渠道确认并提交本地完成记录。 */
    NOTIFICATION_OK,
    /** 业务通知失败已登记重试。 */
    NOTIFICATION_RETRY,
    /** 业务通知耗尽重试，需人工检查渠道并补投。 */
    NOTIFICATION_DEAD,
    /** 后台轮询本身异常。 */
    SCHEDULER_ERROR,
    /** 归档校验及数据库清空已提交。 */
    ARCHIVE_OK,
    /** 快照变化或另一个实例已归档，本次不清空。 */
    ARCHIVE_SKIPPED,
    /** 写入、校验或提交失败，需查看平台错误日志。 */
    ARCHIVE_ERROR,
    /** 单实例超过归档容量预算，在线数据保留。 */
    ARCHIVE_OVERSIZE,
    /** 一次低频补偿检查完成，包含幂等跳过。 */
    COMPENSATION_CHECK,
    /** 补偿检查失败，下轮游标周期再访。 */
    COMPENSATION_ERROR
  }
  /** 兼容手工装配与关闭监控时的空实现，不创建注册表或线程。 */
  public static final PlatformMetrics DISABLED = new PlatformMetrics(false);
  /** 私有注册表，不与其他应用的全局注册表混用，也不注册用户提供的采集回调。 */
  private final MeterRegistry registry;
  /** 本组件拥有的适配器；为空表示禁用，销毁时统一关闭。 */
  private final MonitoringBackend backend;
  /** 与运行指标共用后端的对账业务指标。 */
  private final BusinessMetrics business;
  /** 读取业务埋点目录，不创建额外注册表。 */
  public BusinessMetrics business() {
    return business;
  }

  /** 每种操作一组固定标签指标。 */
  private final Map<Operation, OperationMeters> operations = new EnumMap<>(Operation.class);
  /** 固定后台事件计数。 */
  private final Map<WorkEvent, Counter> work = new EnumMap<>(WorkEvent.class);
  /** 已提交的结果变更计数；同一实例可有多次变更，不等于当前状态数量。 */
  private final Map<String, Counter> results = new LinkedHashMap<>();
  /** 已配置租户的拒绝次数；只能在启动时注册标签，不能由请求内容创建。 */
  private final Map<String, Counter> tenantRejections =
      new java.util.concurrent.ConcurrentHashMap<>();

  /** 初始化有界指标目录；关闭时保留直接调用业务的行为。 */
  public PlatformMetrics(boolean enabled) {
    this(enabled ? MonitoringBackends.open(Collections.singletonList("PROMETHEUS")) : null);
  }

  /** 使用显式后端；所有权交给当前组件，支持单后端或组合后端，核心不依赖任何厂商类型。 */
  public PlatformMetrics(MonitoringBackend backend) {
    this.backend = backend;
    this.registry = backend == null ? null : backend.registry();
    this.business = new BusinessMetrics(registry);
    if (registry == null) return;
    Gauge.builder(
            "reconcile.platform.monitoring.heartbeat",
            this,
            ignored -> System.currentTimeMillis() / 1000.0)
        .description("Platform metric collection Unix timestamp in seconds")
        .register(registry);
    for (Operation operation : Operation.values())
      operations.put(operation, new OperationMeters(operation));
    for (WorkEvent event : WorkEvent.values())
      work.put(
          event,
          Counter.builder("reconcile.platform.work")
              .description("Background delivery attempts by outcome")
              .tag("event", event.name())
              .register(registry));
    for (String status :
        Arrays.asList(
            "WAIT", "MATCH", "PASS", "DIFF", "MISSING", "UNCOMPARABLE", "ERROR", "OBSERVED"))
      results.put(
          status,
          Counter.builder("reconcile.platform.result.changes")
              .description("Committed result transitions, not unique cases")
              .tag("status", status)
              .register(registry));
  }

  /** 固定操作的并发数、耗时分桶和调用结果。 */
  private final class OperationMeters {
    /** 当前执行中的调用数，失败也会归还。 */
    private final AtomicInteger active = new AtomicInteger();
    /** 操作耗时，Prometheus 导出秒、SkyWalking 导出毫秒；仅使用固定 SLO 桶，不额外生成动态分位数。 */
    private final Timer timer;
    /** 每种调用结果的单调计数。 */
    private final Map<Outcome, Counter> outcomes = new EnumMap<>(Outcome.class);
    /** 启动时一次注册，无业务数据参与标签。 */
    private OperationMeters(Operation operation) {
      Gauge.builder("reconcile.platform.inflight", active, AtomicInteger::get)
          .description("Currently executing platform calls")
          .tag("operation", operation.name())
          .register(registry);
      timer =
          Timer.builder("reconcile.platform.operation.duration")
              .description("Platform operation duration including storage")
              .tag("operation", operation.name())
              .serviceLevelObjectives(
                  Duration.ofMillis(5),
                  Duration.ofMillis(25),
                  Duration.ofMillis(100),
                  Duration.ofMillis(500),
                  Duration.ofSeconds(1),
                  Duration.ofSeconds(5),
                  Duration.ofSeconds(15))
              .register(registry);
      for (Outcome outcome : Outcome.values())
        outcomes.put(
            outcome,
            Counter.builder("reconcile.platform.operations")
                .description("Completed platform calls by outcome")
                .tags("operation", operation.name(), "outcome", outcome.name())
                .register(registry));
    }
  }

  /** 执行业务并在返回后统计；保留原始返回值和异常，不改变幂等、事务或重试语义。 */
  public <T> T measure(Operation operation, Supplier<T> action) {
    if (registry == null) return action.get();
    OperationMeters meters = operations.get(operation);
    long start = System.nanoTime();
    meters.active.incrementAndGet();
    Outcome outcome = Outcome.ERROR;
    try {
      T value = action.get();
      outcome =
          value instanceof Receipt && "DUPLICATE".equals(((Receipt) value).status)
              ? Outcome.DUPLICATE
              : Outcome.SUCCESS;
      return value;
    } catch (ProtocolException failure) {
      outcome = classify(failure.status);
      throw failure;
    } finally {
      meters.active.decrementAndGet();
      final Outcome completed = outcome;
      recordSafely(
          () -> {
            meters.outcomes.get(completed).increment();
            meters.timer.record(System.nanoTime() - start, TimeUnit.NANOSECONDS);
          });
    }
  }

  /** 允许后台执行器保留受检异常，避免为埋点改变异常类型。 */
  @FunctionalInterface
  public interface CheckedAction {
    /** 执行一次后台动作；失败由原调度器决定重试或死信。 */
    void run() throws Exception;
  }

  /** 记录后台动作耗时，原始受检异常直接传递给调用方。 */
  public void measureChecked(Operation operation, CheckedAction action) throws Exception {
    if (registry == null) {
      action.run();
      return;
    }
    OperationMeters meters = operations.get(operation);
    long start = System.nanoTime();
    meters.active.incrementAndGet();
    Outcome outcome = Outcome.ERROR;
    try {
      action.run();
      outcome = Outcome.SUCCESS;
    } catch (ProtocolException failure) {
      outcome = classify(failure.status);
      throw failure;
    } finally {
      meters.active.decrementAndGet();
      final Outcome completed = outcome;
      recordSafely(
          () -> {
            meters.outcomes.get(completed).increment();
            meters.timer.record(System.nanoTime() - start, TimeUnit.NANOSECONDS);
          });
    }
  }

  /** 将状态码归入固定分类；异常消息不能作为标签。 */
  private Outcome classify(int status) {
    if (status == 409) return Outcome.CONFLICT;
    if (status == 429) return Outcome.BUSY;
    return status >= 500 ? Outcome.ERROR : Outcome.REJECTED;
  }

  /** 事务提交后记录结果变更；未知状态不产生新标签。 */
  public void resultCommitted(String status) {
    if (registry != null && results.containsKey(status))
      recordSafely(() -> results.get(status).increment());
  }

  /** 在投递结果已确定之后记录一次后台尝试；不把等待轮询计成业务工作量。 */
  public void work(WorkEvent event) {
    if (registry != null) recordSafely(() -> work.get(event).increment());
  }

  /** 仅供可信租户配置初始化时调用；内存开销与已配置租户数成正比。 */
  public void registerTenant(String tenant) {
    if (registry != null)
      tenantRejections.computeIfAbsent(
          tenant,
          value ->
              Counter.builder("reconcile.platform.tenant.rejections")
                  .description("Local tenant quota rejections before database access")
                  .tag("tenant", value)
                  .register(registry));
  }

  /** 已知租户过载拒绝计数；伪造或未知租户不会增加指标基数。 */
  public void tenantRejected(String tenant) {
    Counter counter = tenantRejections.get(tenant);
    if (counter != null) recordSafely(counter::increment);
  }

  /** 运行指标失败不能覆盖业务异常，也不能把已提交数据伪装为提交失败。 */
  private void recordSafely(Runnable action) {
    try {
      action.run();
    } catch (RuntimeException ignored) {
      // 私有内存注册表无远程调用；监控失败时仍保持原业务执行结果。
    }
  }

  /** 导出当前进程内存指标；没有任何数据库依赖，关闭时返回空文本。 */
  public String scrape() {
    return backend == null ? "" : backend.scrape();
  }

  /** 只有部署选择 Prometheus 适配器时才开放抓取；SkyWalking 模式不需要抓取令牌。 */
  public boolean prometheusEnabled() {
    return backend != null && backend.supportsPrometheus();
  }

  /** 是否创建了运行指标注册表。 */
  public boolean enabled() {
    return registry != null;
  }

  /** 关闭本组件拥有的注册表；推送后端同时停止采集线程并执行有界关闭。 */
  @Override
  public void close() {
    if (backend != null) backend.close();
  }
}
