package io.reconcile.server.service;

import static io.reconcile.store.Database.*;

import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.support.Json;
import io.reconcile.api.transport.EvidenceBatch;
import io.reconcile.engine.executor.BuiltinRules;
import io.reconcile.server.config.ValidationServerProperties;
import io.reconcile.server.monitoring.BusinessMetrics.Event;
import io.reconcile.server.monitoring.BusinessMetrics.Phase;
import io.reconcile.server.monitoring.PlatformMetrics;
import io.reconcile.server.monitoring.PlatformMetrics.Operation;
import io.reconcile.server.schedule.ScheduledWork;
import io.reconcile.server.schedule.SchedulingMode;
import io.reconcile.store.Database;
import io.reconcile.store.queue.DurableQueue;
import io.reconcile.store.repository.RelationalStore;
import io.reconcile.store.routing.SingleStorageRouter;
import io.reconcile.store.routing.StorageRouter;
import java.sql.*;
import java.util.*;
import java.util.function.LongSupplier;

/** 对账平台状态与事务入口。负责计划发布、证据去重、数据归组、任务生成、结果汇总和差异处理；校验执行不持有实例数据库锁。 */
@org.springframework.stereotype.Service
public final class ValidationService {
  /** 平台任务调度队列名称，数据齐全后在事务内入队。 */
  public static final String DISPATCH = "DISPATCH";
  /** 平台到期检查队列名称，通过到期索引检查缺边/缺报告。 */
  public static final String DEADLINE = "DEADLINE";

  /** 平台待发送调度事件队列；仅 ROCKETMQ 模式使用，沿用 durable_work，无需业务库建表。 */
  public static final String ROCKETMQ_OUTBOUND = "ROCKETMQ_OUTBOUND";
  /** 本实例固定调度模式，运行期间不热切换。 */
  private final SchedulingMode schedulingMode;

  /** 平台或可选远程执行器的持久层；采集 SDK 不依赖此对象。 */
  private final Database db;
  /** 关系表存储装配器，保留外部协议但不保存整段实例JSON。 */
  private final RelationalStore store;
  /** 本期固定单库；分片实现及迁移完成前不能仅更改配置宣称支持分库。 */
  private final StorageRouter storageRouter = new SingleStorageRouter();
  /** 可选租户授权表；普通单租户构造不需要。 */
  @org.springframework.beans.factory.annotation.Autowired(required = false)
  private io.reconcile.server.tenant.TenantRegistry tenantRegistry;
  /** 多租户入口先检查应用归属，固定后台服务继续使用自己的数据库。 */
  private void authorizeTenantApp(String appId) {
    if (tenantRegistry != null)
      tenantRegistry.verifyApp(io.reconcile.api.security.TenantContext.required(), appId);
  }

  /** 可选进程指标；Spring 注入共享实例，手工装配默认关闭。 */
  private PlatformMetrics operationalMetrics = PlatformMetrics.DISABLED;

  /** 仅在容器或固定租户服务初始化时装配，禁止运行中通过请求修改。 */
  @org.springframework.beans.factory.annotation.Autowired(required = false)
  public void setOperationalMetrics(PlatformMetrics metrics) {
    this.operationalMetrics = java.util.Objects.requireNonNull(metrics, "metrics");
  }

  /** 后台 Worker 和查询服务复用同一注册表，不各自创建指标。 */
  public PlatformMetrics operationalMetrics() {
    return operationalMetrics;
  }

  /** 平台通知登记器；未装配时沿用原流程。 */
  private io.reconcile.server.notification.NotificationService notifications;
  /** 初始化时装配；登记方法只使用当前结果事务。 */
  @org.springframework.beans.factory.annotation.Autowired(required = false)
  public void setNotifications(io.reconcile.server.notification.NotificationService service) {
    this.notifications = service;
  }

  /** 带租约和幂等键的持久任务队列，数据提交与任务登记同事务。 */
  private final DurableQueue queue;
  /** 可注入毫秒时钟，测试可控制时间，生产使用系统时钟。 */
  private final LongSupplier clock;

  /** 构造ValidationService，固定所需依赖和运行参数；对账平台状态与事务入口。负责计划发布、证据去重、数据归组、任务生成、结果汇总和差异处理；校验执行不持有实例数据库锁。 */
  public ValidationService(
      @org.springframework.beans.factory.annotation.Qualifier("platformDatabase") Database db) {
    this(db, System::currentTimeMillis);
  }

  /** 构造ValidationService，固定所需依赖和运行参数；对账平台状态与事务入口。负责计划发布、证据去重、数据归组、任务生成、结果汇总和差异处理；校验执行不持有实例数据库锁。 */
  public ValidationService(Database db, LongSupplier clock) {
    this(db, clock, SchedulingMode.MYSQL);
  }

  /** Spring 部署入口：使用统一配置决定后续新任务的调度方式。 */
  @org.springframework.beans.factory.annotation.Autowired
  public ValidationService(
      @org.springframework.beans.factory.annotation.Qualifier("platformDatabase") Database db,
      ValidationServerProperties properties) {
    this(db, System::currentTimeMillis, properties.getSchedulingMode());
  }

  /** 显式指定时钟与调度模式，供普通 Java 装配和集成测试使用。 */
  public ValidationService(Database db, LongSupplier clock, SchedulingMode schedulingMode) {
    this.schedulingMode = Objects.requireNonNull(schedulingMode, "schedulingMode");
    db.requireFlatSchema();
    this.db = db;
    this.store = new RelationalStore(db);
    this.queue = new DurableQueue(db);
    this.clock = clock;
  }

  /** 根据应用、场景、计划生成规范化摘要键，避免字符串拼接碰撞。 */
  private String planKey(String app, String scene, String plan) {
    return Json.digest(Arrays.asList(app, scene, plan));
  }

  /** 生成对账实例键；新流程使用包含计划和阶段的重载，兼容重载不用于新实例入库。 */
  public static String caseId(String app, String scene, String run, String match) {
    return Json.digest(Arrays.asList(app, scene, run, match));
  }

  /** 新实例键包含计划和阶段，避免未来不同对账计划或结果阶段互相覆盖。 */
  public static String caseId(
      String app, String scene, String plan, String run, String stage, String match) {
    return Json.digest(Arrays.asList(app, scene, plan, run, stage, match));
  }

  /** 管理员发布不可变计划；校验来源和执行器配置，相同内容幂等，不允许原地覆盖。 */
  public void registerScene(String principal, ScenePlan incoming) {
    db.tx(
        c -> {
          registerSceneInTransaction(principal, incoming);
          return null;
        });
  }

  /** 在调用方已开启的事务内注册计划，供配置产物与计划原子发布；禁止直接对外暴露。 */
  // TODO(APPROVAL_PROVIDER): 将/scenes直接注册和全部工作台发布入口纳入同一审批服务授权，防止旁路发布。
  void registerSceneInTransaction(String principal, ScenePlan incoming) {
    if (!"admin".equals(principal)) throw new ProtocolException(403, "Administrator required");
    ScenePlan plan = Json.copy(incoming, ScenePlan.class);
    authorizeTenantApp(plan.appId);
    validatePlan(plan);
    String key = planKey(plan.appId, plan.sceneId, plan.planId);
    ScenePlan old = store.plan(key);
    if (old != null) {
      if (!Json.digest(old).equals(Json.digest(plan)))
        throw new ProtocolException(409, "Plan is immutable; register a new planId");
    } else store.insertPlan(plan, clock.getAsLong());
  }

  /** 检查标识、必需规则、数据侧和执行器权限；不合法配置在采集前拒绝。 */
  private void validatePlan(ScenePlan p) {
    Json.id(p.appId);
    Json.id(p.sceneId);
    Json.id(p.planId);
    Json.require(p.validationType != null, "validationType required");
    Json.require(
        p.sources != null && !p.sources.isEmpty() && p.sources.size() <= 16,
        "Expected sources required");
    p.sources.forEach(
        (side, principal) -> {
          Json.id(side);
          Json.id(principal);
        });
    Json.require(
        p.evidenceTimeoutMs > 0 && p.evidenceTimeoutMs <= 7 * 86400000L,
        "Invalid evidence deadline");
    if (p.validationType == ValidationType.SINGLE_VALIDATE)
      Json.require(p.sources.size() == 1, "Single validation requires one side");
    if (p.validationType == ValidationType.PAIR_COMPARE)
      Json.require(p.sources.size() >= 2, "Pair comparison requires two sides");
    Json.require(p.checks != null && p.executors != null, "Checks and executors required");
    if (p.validationType == ValidationType.OBSERVE_ONLY) {
      Json.require(p.checks.isEmpty(), "Observe-only cannot claim rule validation");
      return;
    }
    Json.require(!p.checks.isEmpty() && p.checks.size() <= 100, "1..100 checks required");
    Set<String> ids = new HashSet<>();
    boolean required = false;
    for (CheckSpec check : p.checks) {
      Json.require(check != null, "Null rule");
      Json.require(
          check.params != null && Json.write(check.params).length() <= 65536,
          "Rule params too large");
      Json.id(check.checkId);
      Json.id(check.validatorId);
      Json.id(check.executorRef);
      Json.require(ids.add(check.checkId), "Duplicate checkId");
      required |= check.required;
      ExecutorSpec e = p.executors.get(check.executorRef);
      Json.require(
          e != null && check.executorRef.equals(e.executorRef) && e.type != null,
          "Missing executor");
      Json.id(e.principal);
      Json.require(e.timeoutMs > 0 && e.timeoutMs <= 300000, "Invalid executor timeout");
      if (e.type == ExecutorType.BUILTIN
          || e.type == ExecutorType.SCRIPT
          || e.type == ExecutorType.EXTENSION) {
        Json.require(
            "platform".equals(e.principal)
                && (e.type != ExecutorType.BUILTIN
                    || ("BUILTIN".equals(check.validatorId)
                        && (check.mode != null || BuiltinRules.TYPES.contains(check.ruleType)))),
            "Invalid builtin executor/rule");
      } else {
        Json.require(
            !"platform".equals(e.principal), "External executor cannot impersonate platform");
        Json.require(
            e.endpoint != null && !e.endpoint.trim().isEmpty(), "Executor endpoint required");
      }
    }
    Json.require(required, "At least one required check is necessary");
  }
  /** 采样时先登记实例，允许全部结果缺失时仍能触发到期检查；需要可信应用身份。 */
  public Receipt openCase(String principal, EvidenceEvent event) {
    return operationalMetrics.measure(Operation.OPEN_CASE, () -> ingest(principal, event, false));
  }

  /** 接收单侧固定结果，在事务内执行去重、归组、权限校验和任务登记。 */
  public Receipt submitEvidence(String principal, EvidenceEvent event) {
    return operationalMetrics.measure(Operation.EVIDENCE, () -> ingest(principal, event, true));
  }

  /** 每条沿用原接收入口的租户权限、限额、幂等和事务。首个失败之后全部标记未尝试。 不启动并行任务，避免跨线程丢失租户上下文；已提交前缀不因后续失败回滚。 */
  public EvidenceBatch.Response submitEvidenceBatch(
      String principal, EvidenceBatch.Request request) {
    EvidenceBatch.validate(request);
    EvidenceBatch.Response response = new EvidenceBatch.Response();
    boolean failed = false;
    for (int i = 0; i < request.events.size(); i++) {
      EvidenceEvent event = request.events.get(i);
      EvidenceBatch.Item item = new EvidenceBatch.Item();
      item.index = i;
      item.errorCode = 0;
      item.eventId = event.eventId;
      if (failed) {
        item.errorCode = 424;
        item.retryable = true;
      } else {
        try {
          item.receipt = submitEvidence(principal, event);
        } catch (ProtocolException e) {
          item.errorCode = e.status;
        } catch (IllegalArgumentException e) {
          item.errorCode = 422;
        } catch (RuntimeException e) {
          item.errorCode = 503;
        }
        if (item.errorCode != 0) {
          failed = true;
          item.retryable = item.errorCode == 429 || item.errorCode >= 500;
        }
      }
      response.items.add(item);
    }
    return response;
  }

  /** 统一处理实例声明与结果上报；数据齐全后原子创建校验任务及到期索引。 */
  private Receipt ingest(String principal, EvidenceEvent incoming, boolean withResult) {
    if (incoming != null) io.reconcile.api.security.TenantContext.verify(incoming.tenantId);
    Json.require(
        incoming != null
            && Json.write(incoming).getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                <= 1024 * 1024,
        "Evidence exceeds 1 MiB");
    EvidenceEvent e = Json.copy(incoming, EvidenceEvent.class);
    Json.id(e.eventId);
    Json.id(e.stage);
    Json.id(e.appId);
    authorizeTenantApp(e.appId);
    Json.id(e.sceneId);
    Json.id(e.planId);
    Json.id(e.runId);
    Json.require(
        e.matchKey != null && !e.matchKey.isEmpty() && e.matchKey.length() <= 512,
        "matchKey required");
    if (withResult) {
      Json.id(e.side);
      Json.require(
          e.result != null && e.evidence != null && e.input != null && e.observedAt > 0,
          "Result and contemporaneous input/evidence required");
    }
    String id = caseId(e.appId, e.sceneId, e.planId, e.runId, e.stage, e.matchKey);
    storageRouter.route(e.appId, id);
    String eventKey = Json.digest(Arrays.asList(principal, e.appId, e.sceneId, e.eventId));
    String digest = Json.digest(Arrays.asList(withResult, e));
    return db.tx(
        c -> {
          ScenePlan plan = store.plan(planKey(e.appId, e.sceneId, e.planId));
          if (plan == null) throw new ProtocolException(404, "Unknown scene plan");
          if (withResult
              ? !principal.equals(plan.sources.get(e.side))
              : !principal.equals(plan.appId))
            throw new ProtocolException(403, "Source not authorized for scene/side");
          String old = store.inboxDigest(eventKey);
          if (old != null) {
            if (!old.equals(digest)) throw new ProtocolException(409, "Event ID conflict");
            return new Receipt(id, "DUPLICATE");
          }
          CaseView cv = load(c, id, true);
          if (cv == null) {
            // 只阻止新实例；已经接收的实例、重试和补齐数据仍按固定计划处理。
            String managedStatus =
                db.mapper(io.reconcile.store.mapper.ManagedMapper.class)
                    .sceneStatus(ManagedDesignService.sceneKey(e.appId, e.sceneId));
            if (managedStatus != null && !"ACTIVE".equals(managedStatus))
              throw new ProtocolException(409, "Scene does not accept new cases: " + managedStatus);
            cv = new CaseView();
            cv.caseId = id;
            cv.appId = e.appId;
            cv.sceneId = e.sceneId;
            cv.runId = e.runId;
            cv.matchKey = e.matchKey;
            cv.stage = e.stage;
            cv.plan = plan;
            cv.deadlineAt = clock.getAsLong() + plan.evidenceTimeoutMs;
            store.insertCase(cv, clock.getAsLong());
            operationalMetrics.business().event(cv.plan.validationType, Event.CASE_CREATED);
            schedule(c, DEADLINE, "case-deadline:" + id, id, null, cv.deadlineAt);
          }
          if (!cv.plan.planId.equals(e.planId))
            throw new ProtocolException(409, "Case already bound to another plan");
          boolean wasReady = cv.results.keySet().containsAll(cv.plan.sources.keySet());
          if (withResult) {
            EvidenceEvent before = cv.results.get(e.side);
            if (before != null && !evidenceDigest(before).equals(evidenceDigest(e)))
              throw new ProtocolException(
                  409, "Conflicting terminal evidence; use a new runId for revalidation");
            if (before == null) {
              if (cv.archivedAt > 0)
                throw new ProtocolException(
                    409, "Archived case is sealed; use a new runId for revalidation");
              store.insertEvidence(id, e, principal, clock.getAsLong());
              cv.results.put(e.side, e);
              operationalMetrics.business().event(cv.plan.validationType, Event.EVIDENCE_ACCEPTED);
              if (clock.getAsLong() > cv.deadlineAt)
                operationalMetrics.business().event(cv.plan.validationType, Event.EVIDENCE_LATE);
              if (e.executionError != null)
                operationalMetrics
                    .business()
                    .event(cv.plan.validationType, Event.EVIDENCE_EXECUTION_ERROR);
            }
          }
          store.insertInbox(eventKey, digest, id, principal, e, withResult, clock.getAsLong());
          if (!wasReady && cv.results.keySet().containsAll(cv.plan.sources.keySet())) {
            operationalMetrics.business().event(cv.plan.validationType, Event.CASE_READY);
            if (clock.getAsLong() > cv.deadlineAt)
              operationalMetrics.business().event(cv.plan.validationType, Event.CASE_READY_LATE);
            operationalMetrics
                .business()
                .duration(cv.plan.validationType, Phase.EVIDENCE_WAIT, caseAge(cv));
            if ("MISSING".equals(cv.status))
              operationalMetrics.business().event(cv.plan.validationType, Event.CASE_LATE_RECOVERY);
            if (cv.plan.validationType == ValidationType.OBSERVE_ONLY) {
              publish(c, cv, "OBSERVED");
              operationalMetrics
                  .business()
                  .completed(cv.plan.validationType, "OBSERVED", caseAge(cv));
            } else {
              createTasks(c, cv);
              publish(c, cv, "WAIT");
            }
          }
          save(c, cv);
          return new Receipt(id, "ACCEPTED");
        });
  }

  /** 计算该侧终态证据摘要，忽略传输事件标识以识别内容一致的重复上报。 */
  private String evidenceDigest(EvidenceEvent e) {
    return Json.digest(
        Arrays.asList(
            e.side, e.stage, e.input, e.result, e.evidence, e.executionError, e.observedAt));
  }

  /** 按执行器分组规则，固定输入和规则摘要，并与实例更新同事务写入调度/到期队列。 */
  private void createTasks(Connection c, CaseView cv) throws Exception {
    Map<String, List<CheckSpec>> groups = new LinkedHashMap<>();
    for (CheckSpec check : cv.plan.checks)
      groups.computeIfAbsent(check.executorRef, k -> new ArrayList<>()).add(check);
    String planDigest = Json.digest(cv.plan), evidenceDigest = Json.digest(cv.results);
    for (Map.Entry<String, List<CheckSpec>> group : groups.entrySet()) {
      ExecutorSpec executor = cv.plan.executors.get(group.getKey());
      ValidationTask t = new ValidationTask();
      t.caseId = cv.caseId;
      t.appId = cv.appId;
      t.sceneId = cv.sceneId;
      t.executorRef = executor.executorRef;
      t.principal = executor.principal;
      t.executor = executor;
      t.planDigest = planDigest;
      t.evidenceDigest = evidenceDigest;
      t.validationType = cv.plan.validationType;
      t.results = cv.results;
      t.checks = group.getValue();
      t.deadlineAt = clock.getAsLong() + executor.timeoutMs;
      t.taskId = Json.digest(Arrays.asList(cv.caseId, planDigest, evidenceDigest, t.executorRef));
      TaskState state = new TaskState();
      state.task = t;
      cv.tasks.put(t.taskId, state);
      store.insertTask(state, clock.getAsLong());
      operationalMetrics.business().event(cv.plan.validationType, Event.TASK_CREATED);
      schedule(c, DISPATCH, "dispatch:" + t.taskId, cv.caseId, t.taskId, clock.getAsLong());
      schedule(c, DEADLINE, "task-deadline:" + t.taskId, cv.caseId, t.taskId, t.deadlineAt);
    }
  }

  /** 获取服务固定调度模式，保证 Worker 与任务登记使用同一配置。 */
  public SchedulingMode schedulingMode() {
    return schedulingMode;
  }

  /** 数据和调度登记在同一事务；ROCKETMQ 模式立即登记待发送项，网络发送在事务提交后执行。 */
  private void schedule(
      Connection c, String queueName, String id, String caseId, String taskId, long at) {
    if (schedulingMode == SchedulingMode.MYSQL) {
      queue.enqueueReference(c, queueName, id, caseId, taskId, at);
      return;
    }
    ScheduledWork work = new ScheduledWork();
    work.eventId = id;
    work.caseId = caseId;
    work.taskId = taskId;
    work.executeAt = at;
    work.kind =
        DISPATCH.equals(queueName)
            ? ScheduledWork.Kind.DISPATCH
            : taskId == null ? ScheduledWork.Kind.CASE_DEADLINE : ScheduledWork.Kind.TASK_DEADLINE;
    work.validate();
    queue.enqueueMessage(
        c, ROCKETMQ_OUTBOUND, id, Json.write(work), caseId, taskId, clock.getAsLong());
  }

  /** 验证执行者、任务摘要和规则覆盖；幂等保存完整回报后汇总实例状态。 */
  public Receipt reportValidation(String principal, ValidationReport incoming) {
    return operationalMetrics.measure(
        Operation.REPORT, () -> reportValidationInternal(principal, incoming));
  }

  /** 保留原始业务与事务边界，由外层统一记录运行指标。 */
  private Receipt reportValidationInternal(String principal, ValidationReport incoming) {
    ValidationReport report = Json.copy(incoming, ValidationReport.class);
    Json.id(report.taskId);
    return db.tx(
        c -> {
          String caseId = store.taskCaseId(report.taskId);
          if (caseId == null) throw new ProtocolException(404, "Unknown task");
          CaseView cv = load(c, caseId, true);
          TaskState state = cv.tasks.get(report.taskId);
          ValidationTask t = state.task;
          if (!principal.equals(t.principal))
            throw new ProtocolException(403, "Wrong executor principal");
          if (!Objects.equals(t.caseId, report.caseId)
              || !Objects.equals(t.executorRef, report.executorRef)
              || !Objects.equals(t.planDigest, report.planDigest)
              || !Objects.equals(t.evidenceDigest, report.evidenceDigest))
            throw new ProtocolException(409, "Report does not match task snapshot");
          if (report.checks == null || report.checks.isEmpty() || report.costMs < 0)
            throw new ProtocolException(422, "Invalid report");
          Set<String> expected = new HashSet<>();
          for (CheckSpec check : t.checks) expected.add(check.checkId);
          Set<String> actual = new HashSet<>();
          for (CheckResult check : report.checks)
            if (check == null
                || check.status == null
                || !expected.contains(check.checkId)
                || !actual.add(check.checkId))
              throw new ProtocolException(422, "Unknown/duplicate/invalid check");
          // Missing required OR optional checks are visible protocol gaps, not implicit PASS.
          if (!actual.equals(expected)) throw new ProtocolException(422, "Incomplete report");
          report.checks.sort(Comparator.comparing(x -> x.checkId));
          String digest = Json.digest(report.checks);
          if (state.reportDigest != null) {
            if (!state.reportDigest.equals(digest))
              throw new ProtocolException(409, "Conflicting terminal report");
            return new Receipt(t.taskId, "DUPLICATE");
          }
          if (cv.archivedAt > 0)
            throw new ProtocolException(
                409, "Archived case is sealed; use a new runId for revalidation");
          operationalMetrics.business().event(cv.plan.validationType, Event.TASK_REPORTED);
          if (clock.getAsLong() > t.deadlineAt)
            operationalMetrics.business().event(cv.plan.validationType, Event.TASK_REPORT_LATE);
          if ("TIMEOUT".equals(state.status))
            operationalMetrics.business().event(cv.plan.validationType, Event.TASK_LATE_RECOVERY);
          operationalMetrics
              .business()
              .duration(
                  cv.plan.validationType,
                  Phase.TASK_REPORT,
                  clock.getAsLong() - (t.deadlineAt - t.executor.timeoutMs));
          Map<String, CheckSpec> specs = new HashMap<>();
          for (CheckSpec spec : t.checks) specs.put(spec.checkId, spec);
          for (CheckResult result : report.checks)
            operationalMetrics
                .business()
                .check(
                    cv.plan.validationType,
                    t.executor.type,
                    specs.get(result.checkId).required,
                    result);
          state.report = report;
          state.reportDigest = digest;
          state.status = "DONE";
          publish(c, cv, aggregate(cv));
          // 每个任务只接受一次报告，因此“最后一份报告到齐”只会发生一次。
          if (cv.tasks.values().stream().allMatch(task -> task.report != null))
            operationalMetrics.business().completed(cv.plan.validationType, cv.status, caseAge(cv));
          save(c, cv);
          return new Receipt(t.taskId, "ACCEPTED");
        });
  }

  /** 汇总必需规则状态；等待、错误、差异、不可比较分别保留，不能将跳过当作通过。 */
  private String aggregate(CaseView cv) {
    boolean wait = false, error = false, fail = false, uncomparable = false;
    for (TaskState s : cv.tasks.values()) {
      if ("TIMEOUT".equals(s.status)) {
        error = true;
        continue;
      }
      if (s.report == null) {
        wait = true;
        continue;
      }
      Map<String, CheckResult> results = new HashMap<>();
      for (CheckResult r : s.report.checks) results.put(r.checkId, r);
      for (CheckSpec spec : s.task.checks) {
        CheckStatus status = results.get(spec.checkId).status;
        if (!spec.required) continue;
        error |= status == CheckStatus.ERROR;
        fail |= status == CheckStatus.FAIL;
        uncomparable |= status == CheckStatus.UNCOMPARABLE || status == CheckStatus.SKIP;
      }
    }
    if (wait) return "WAIT";
    if (error) return "ERROR";
    if (fail) return "DIFF";
    if (uncomparable) return "UNCOMPARABLE";
    return cv.plan.validationType == ValidationType.PAIR_COMPARE ? "MATCH" : "PASS";
  }
  /** 到期时按实例键检查缺边，只在截止时间已到且证据未齐时记录 MISSING。 */
  public void expireCase(String caseId, long now) {
    db.tx(
        c -> {
          io.reconcile.store.mapper.CaseMapper cases =
              db.mapper(io.reconcile.store.mapper.CaseMapper.class);
          io.reconcile.store.entity.CaseRecord header = cases.selectById(caseId);
          if (header == null
              || now < header.getDeadlineAt()
              || !"WAIT".equals(header.getStatus())
              || !cases.missingEvidence(caseId, header.getPlanKey())) return null;
          CaseView cv = load(c, caseId, true);
          if (cv != null
              && !"MISSING".equals(cv.status)
              && now >= cv.deadlineAt
              && !cv.results.keySet().containsAll(cv.plan.sources.keySet())) {
            operationalMetrics.business().event(cv.plan.validationType, Event.CASE_TIMEOUT);
            operationalMetrics
                .business()
                .add(
                    cv.plan.validationType,
                    Event.MISSING_SIDES,
                    cv.plan.sources.keySet().stream()
                        .filter(side -> !cv.results.containsKey(side))
                        .count());
            operationalMetrics
                .business()
                .duration(cv.plan.validationType, Phase.CASE_DEADLINE_LAG, now - cv.deadlineAt);
            publish(c, cv, "MISSING");
            save(c, cv);
          }
          return null;
        });
  }

  /** 到期时按任务键检查缺失报告，记录 TIMEOUT 并重新汇总实例。 */
  public void expireTask(String taskId, long now) {
    db.tx(
        c -> {
          io.reconcile.store.mapper.PlatformSqlMapper sql =
              db.mapper(io.reconcile.store.mapper.PlatformSqlMapper.class);
          io.reconcile.store.entity.StorageRows.TaskRow header = sql.task(taskId);
          if (header == null
              || header.reportDigest != null
              || "TIMEOUT".equals(header.status)
              || now < header.deadlineAt) return null;
          String id = header.caseId;
          CaseView cv = load(c, id, true);
          TaskState s = cv.tasks.get(taskId);
          if (s.report == null && !"TIMEOUT".equals(s.status) && now >= s.task.deadlineAt) {
            operationalMetrics.business().event(cv.plan.validationType, Event.TASK_TIMEOUT);
            operationalMetrics
                .business()
                .duration(cv.plan.validationType, Phase.TASK_DEADLINE_LAG, now - s.task.deadlineAt);
            s.status = "TIMEOUT";
            publish(c, cv, aggregate(cv));
            save(c, cv);
          }
          return null;
        });
  }

  /** 追加结果流水并同步差异记录；原始校验状态和人工处理状态分别保存。 */
  private void publish(Connection c, CaseView cv, String status) throws Exception {
    // A new report may add coverage without changing WAIT/ERROR, so every accepted report gets an
    // event sequence.
    cv.status = status;
    cv.eventSeq++;
    store.insertOutcome(cv, clock.getAsLong());
    // 事务重试或后续存储失败时不记成功变更；提交回调只更新内存，不执行查询或通知。
    if (operationalMetrics.enabled()) {
      org.springframework.transaction.support.TransactionSynchronizationManager
          .registerSynchronization(
              new org.springframework.transaction.support.TransactionSynchronization() {
                @Override
                public void afterCommit() {
                  operationalMetrics.resultCommitted(status);
                }
              });
    }
    Finding old = store.finding(cv.caseId);
    boolean bad = Arrays.asList("DIFF", "ERROR", "UNCOMPARABLE", "MISSING").contains(status);
    String previousFindingStatus = old == null ? null : old.status;
    if (notifications != null) {
      String type =
          bad && !Objects.equals(previousFindingStatus, status)
              ? status
              : Arrays.asList("PASS", "MATCH").contains(status)
                      && Arrays.asList("DIFF", "ERROR", "UNCOMPARABLE", "MISSING")
                          .contains(previousFindingStatus)
                  ? "RECOVERED"
                  : null;
      if (type != null)
        notifications.record(c, cv, type, "NONE", "outcome:" + cv.eventSeq, clock.getAsLong());
    }
    if (bad || old != null) {
      if (old == null)
        operationalMetrics.business().event(cv.plan.validationType, Event.FINDING_CREATED);
      Finding f = old == null ? new Finding() : old;
      f.caseId = cv.caseId;
      if (bad && !Objects.equals(f.status, status) && !"OPEN".equals(f.resolution)) {
        operationalMetrics.business().event(cv.plan.validationType, Event.FINDING_REOPENED);
        f.history.add("Reopened from " + f.resolution);
        f.resolution = "OPEN";
      }
      f.history.add(clock.getAsLong() + " status=" + status + " seq=" + cv.eventSeq);
      f.status = status;
      f.updatedAt = clock.getAsLong();
      store.saveFinding(f, cv, "STATUS");
    }
  }

  /** 鉴权后读取实例快照，禁止跨应用未授权查询。 */
  public CaseView queryCase(String principal, String id) {
    return operationalMetrics.measure(Operation.QUERY_CASE, () -> queryCaseInternal(principal, id));
  }

  /** 保留原始业务与事务边界，由外层统一记录运行指标。 */
  private CaseView queryCaseInternal(String principal, String id) {
    return db.read(
        c -> {
          CaseView cv = load(c, id, false);
          if (cv == null) throw new ProtocolException(404, "Unknown case");
          authorizeRead(principal, cv);
          return cv;
        });
  }

  /** 根据应用、来源、执行者和管理员身份检查读取权限。 */
  void authorizeRead(String principal, CaseView cv) {
    if (!principal.equals(cv.appId)
        && !"admin".equals(principal)
        && !cv.plan.sources.containsValue(principal)
        && cv.tasks.values().stream().noneMatch(s -> principal.equals(s.task.principal)))
      throw new ProtocolException(403, "Case access denied");
  }

  /** 鉴权后读取差异及处理记录，没有差异时返回空。 */
  public Finding queryFinding(String principal, String id) {
    return operationalMetrics.measure(
        Operation.QUERY_FINDING, () -> queryFindingInternal(principal, id));
  }

  /** 保留原始业务与事务边界，由外层统一记录运行指标。 */
  private Finding queryFindingInternal(String principal, String id) {
    return db.read(
        c -> {
          CaseView cv = load(c, id, false);
          if (cv == null) throw new ProtocolException(404, "Unknown case");
          authorizeRead(principal, cv);
          return store.finding(id);
        });
  }

  /** 记录差异处理原因；FIXED 必须关联同业务键、同阶段且通过的新重验实例。 */
  public void handleFinding(String principal, Handling h) {
    operationalMetrics.measure(
        Operation.HANDLE_FINDING,
        () -> {
          handleFindingInternal(principal, h);
          return null;
        });
  }

  /** 保留原始业务与事务边界，由外层统一记录运行指标。 */
  private void handleFindingInternal(String principal, Handling h) {
    db.tx(
        c -> {
          CaseView cv = load(c, h.caseId, true);
          if (cv == null) throw new ProtocolException(404, "Unknown case");
          if (!principal.equals(cv.appId) && !"admin".equals(principal))
            throw new ProtocolException(403, "Owner required");
          Json.require(
              Arrays.asList("OPEN", "EXPECTED", "FIXED", "IGNORED").contains(h.resolution)
                  && h.note != null
                  && !h.note.trim().isEmpty(),
              "Resolution and explanation required");
          Finding f = store.finding(h.caseId);
          if (f == null) throw new ProtocolException(404, "Unknown finding");
          if ("FIXED".equals(h.resolution)) {
            CaseView verified = load(c, h.verifiedCaseId, false);
            Json.require(
                verified != null
                    && !verified.caseId.equals(cv.caseId)
                    && verified.appId.equals(cv.appId)
                    && verified.sceneId.equals(cv.sceneId)
                    && verified.matchKey.equals(cv.matchKey)
                    && verified.stage.equals(cv.stage)
                    && Arrays.asList("PASS", "MATCH").contains(verified.status),
                "A passing revalidation of this business key is required");
          }
          boolean resolutionChanged = !Objects.equals(f.resolution, h.resolution);
          f.history.add(clock.getAsLong() + " " + principal + " " + h.resolution + " " + h.note);
          if (!Objects.equals(f.resolution, h.resolution))
            operationalMetrics.business().handled(h.resolution);
          f.resolution = h.resolution;
          f.owner = principal;
          f.note = h.note;
          f.verifiedCaseId = h.verifiedCaseId;
          f.updatedAt = clock.getAsLong();
          store.saveFinding(f, cv, "HANDLE");
          if (notifications != null && resolutionChanged)
            notifications.record(
                c, cv, "HANDLED", h.resolution, "handling:" + f.history.size(), clock.getAsLong());
          return null;
        });
  }

  /** 按任务标识读取固定任务快照，未知任务返回空。 */
  public ValidationTask task(String id) {
    return db.read(
        c -> {
          String cid = store.taskCaseId(id);
          return cid == null ? null : load(c, cid, false).tasks.get(id).task;
        });
  }

  /** 判断任务是否已有回报或已超时，供重复投递时跳过执行。 */
  public boolean taskFinished(String id) {
    return db.read(
        c -> {
          String cid = store.taskCaseId(id);
          if (cid == null) return true;
          TaskState s = load(c, cid, false).tasks.get(id);
          return s.report != null || "TIMEOUT".equals(s.status);
        });
  }

  /** 按游标和有界条数读取结果变更流水，供数仓/分析增量消费；要求管理员权限。 */
  public java.util.List<com.fasterxml.jackson.databind.JsonNode> outcomes(
      String principal, long after, int limit) {
    if (!"admin".equals(principal)) throw new ProtocolException(403, "Administrator required");
    Json.require(after >= 0 && limit > 0 && limit <= 500, "Invalid cursor/limit");
    return db.read(
        c -> {
          java.util.List<com.fasterxml.jackson.databind.JsonNode> rows =
              new java.util.ArrayList<>();
          for (io.reconcile.store.entity.StorageRows.OutcomeRow record :
              db.mapper(io.reconcile.store.mapper.PlatformSqlMapper.class)
                  .listOutcomes(after, limit)) {
            com.fasterxml.jackson.databind.node.ObjectNode row =
                com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode();
            row.put("cursor", record.sequenceId);
            row.set("outcome", Json.tree(store.outcome(record)));
            rows.add(row);
          }
          return rows;
        });
  }

  /** 读取平台诊断统计；当前为低频数据库计数，不代表已实现高吞吐监控系统。 */
  public Map<String, Long> metrics() {
    return db.tx(
        c -> {
          Map<String, Long> m = new LinkedHashMap<>();
          for (String table :
              Arrays.asList(
                  "validation_case", "validation_task", "validation_finding", "validation_outcome"))
            m.put(
                table,
                db.mapper(io.reconcile.store.mapper.PlatformSqlMapper.class).countTable(table));
          m.put("dead_work", queue.count("DEAD"));
          return m;
        });
  }

  /** 实例固定截止时间减计划等待时限即首次登记时刻，无新增查库或客户端时钟依赖。 */
  private long caseAge(CaseView cv) {
    return Math.max(0, clock.getAsLong() - (cv.deadlineAt - cv.plan.evidenceTimeoutMs));
  }

  /** 在实例行锁保护下从关系表读取完整视图。 */
  private CaseView load(Connection c, String id, boolean lock) {
    return store.loadCase(id, lock);
  }
  /** 只更新实例状态列及首次报告明细，证据和规则不反复写入。 */
  private void save(Connection c, CaseView cv) {
    store.saveCase(cv, clock.getAsLong());
    if (!"WAIT".equals(cv.status)
        && cv.tasks.values().stream().noneMatch(t -> "WAIT".equals(t.status))) {
      List<String> ids = new ArrayList<>();
      ids.add("case-deadline:" + cv.caseId);
      for (String taskId : cv.tasks.keySet()) {
        ids.add("dispatch:" + taskId);
        ids.add("task-deadline:" + taskId);
      }
      // 已完成实例无需继续等待旧的到期消息；有效租约及死信留给原持有者/人工处理。
      db.mapper(io.reconcile.store.mapper.LifecycleMapper.class)
          .retireWork(cv.caseId, ids, clock.getAsLong());
    }
  }
}
