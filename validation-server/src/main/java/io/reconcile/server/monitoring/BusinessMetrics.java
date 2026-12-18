package io.reconcile.server.monitoring;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.reconcile.api.model.Models.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 对账业务指标目录。固定枚举标签，业务事实在原事务提交后计数；没有查库、远程上报或新增消息表。 */
public final class BusinessMetrics {
  /** 持久状态驱动的事件；每个事件含义固定，不能使用场景或业务键动态创建指标。 */
  public enum Event {
    /** 新实例首次入库，包括只声明尚无数据的实例。 */
    CASE_CREATED,
    /** 实例的一侧数据首次入库；相同侧换 eventId 重发也不增加。 */
    EVIDENCE_ACCEPTED,
    /** 首次入库的该侧数据到达平台时已超过实例等数截止时间。 */
    EVIDENCE_LATE,
    /** 首次入库数据携带业务执行异常；不把原始异常内容作为标签。 */
    EVIDENCE_EXECUTION_ERROR,
    /** 实例第一次收齐所有计划声明的数据侧；单边与仅观测同样适用。 */
    CASE_READY,
    /** 到期检查首次将缺数实例标为 MISSING；不代表扫描次数。 */
    CASE_TIMEOUT,
    /** 首次判定 MISSING 时缺失的数据侧数量，可以大于超时实例数。 */
    MISSING_SIDES,
    /** 首次收齐发生在等数截止时间之后，即使到期检查尚未执行也计数。 */
    CASE_READY_LATE,
    /** 曾被标为 MISSING 的实例收齐数据；不表示规则已经通过。 */
    CASE_LATE_RECOVERY,
    /** 校验任务首次登记；同一实例可能按执行器产生多个任务。 */
    TASK_CREATED,
    /** 校验任务的第一份完整合法报告提交成功。 */
    TASK_REPORTED,
    /** 任务截止仍无报告，首次进入 TIMEOUT；包含排队、执行及报告传输。 */
    TASK_TIMEOUT,
    /** 第一份合法报告到达时已超过任务截止时间，与检查是否执行无关。 */
    TASK_REPORT_LATE,
    /** 已进入 TIMEOUT 的任务后来收到第一份合法报告。 */
    TASK_LATE_RECOVERY,
    /** 首次为实例建立问题记录，不随同一实例后续状态重复创建。 */
    FINDING_CREATED,
    /** 非 OPEN 的问题因新的异常状态重新打开。 */
    FINDING_REOPENED
  }

  /** 各阶段耗时均从平台固定的截止时间及计划时限还原起点，不依赖客户端时钟。 */
  public enum Phase {
    /** 首次登记实例到首次收齐数据；含迟到补齐，不含规则执行。 */
    EVIDENCE_WAIT,
    /** 首次登记实例到所有任务报告齐全；仅观测实例在收齐数据时结束。 */
    CASE_COMPLETION,
    /** 创建任务到第一份完整报告到达；含排队、执行、传输。 */
    TASK_REPORT,
    /** 真正判为超时时，检查时刻比截止时刻晚了多久；幂等重查不计。 */
    CASE_DEADLINE_LAG,
    /** 任务实际判为缺报告超时的检查延迟。 */
    TASK_DEADLINE_LAG
  }

  /** 空注册表表示禁用；不创建任何定时器或额外线程。 */
  private final MeterRegistry registry;
  /** 按验证类型预先分配事件计数。 */
  private final Map<ValidationType, Map<Event, Counter>> events =
      new EnumMap<>(ValidationType.class);
  /** 按验证类型预先分配阶段计时器。 */
  private final Map<ValidationType, Map<Phase, Timer>> durations =
      new EnumMap<>(ValidationType.class);
  /** 全部报告到齐后的唯一完成结论；不会因早期 TIMEOUT 再补报而重复。 */
  private final Map<String, Counter> completions = new HashMap<>();
  /** 被平台接受的规则结论；必需与可选规则分开。 */
  private final Map<String, Counter> checks = new HashMap<>();
  /** 规则报告中的固定超时原因，不能将所有 ERROR 都当超时。 */
  private final Map<String, Counter> timeouts = new HashMap<>();
  /** 问题处理状态真正发生变更的次数，不包括只改备注。 */
  private final Map<String, Counter> handling = new HashMap<>();
  /** 平台本地规则入口的一次执行尝试耗时，不含数据库读取及报告提交。 */
  private final Map<ExecutorType, Timer> executions = new EnumMap<>(ExecutorType.class);
  /** 已完成实例的有限结论目录；缺数与缺报告单独计超时，不伪装成完成。 */
  private static final List<String> COMPLETED =
      Arrays.asList("MATCH", "PASS", "DIFF", "UNCOMPARABLE", "ERROR", "OBSERVED");
  /** 固定协议原因白名单；第三方自定义 reasonCode 不会产生新时间序列。 */
  private static final List<String> TIMEOUT_CAUSES =
      Arrays.asList("SCRIPT_TIMEOUT", "VALIDATOR_TIMEOUT", "RULE_DEADLINE_EXCEEDED");

  /** 复用平台私有注册表，同时支持 Prometheus 与 SkyWalking 组合后端。 */
  BusinessMetrics(MeterRegistry registry) {
    this.registry = registry;
    if (registry == null) return;
    for (ValidationType type : ValidationType.values()) {
      Map<Event, Counter> counters = new EnumMap<>(Event.class);
      events.put(type, counters);
      for (Event event : Event.values())
        counters.put(
            event,
            Counter.builder(
                    "reconcile.business." + event.name().toLowerCase(Locale.ROOT).replace('_', '.'))
                .description("Committed reconciliation business event: " + event.name())
                .tag("validation_type", type.name())
                .register(registry));
      Map<Phase, Timer> timers = new EnumMap<>(Phase.class);
      durations.put(type, timers);
      for (Phase phase : Phase.values())
        timers.put(
            phase,
            timer("reconcile.business.stage.duration", "Platform reconciliation stage duration")
                .tags("validation_type", type.name(), "phase", phase.name())
                .register(registry));
      for (String status : COMPLETED)
        completions.put(
            type + ":" + status,
            Counter.builder("reconcile.business.case.completed")
                .description("Cases with all required sides and all task reports, once per case")
                .tags("validation_type", type.name(), "status", status)
                .register(registry));
      for (ExecutorType executor : ExecutorType.values())
        for (CheckStatus status : CheckStatus.values())
          for (boolean required : new boolean[] {true, false})
            checks.put(
                checkKey(type, executor, status, required),
                Counter.builder("reconcile.business.check.results")
                    .description("Accepted check results, excluding duplicate reports")
                    .tags(
                        "validation_type",
                        type.name(),
                        "executor_type",
                        executor.name(),
                        "status",
                        status.name(),
                        "required",
                        String.valueOf(required))
                    .register(registry));
      for (String cause : TIMEOUT_CAUSES)
        timeouts.put(
            type + ":" + cause,
            Counter.builder("reconcile.business.rule.timeouts")
                .description("Accepted rule errors with a known timeout reason")
                .tags("validation_type", type.name(), "cause", cause)
                .register(registry));
    }
    for (String resolution : Arrays.asList("OPEN", "FIXED", "EXPECTED", "IGNORED"))
      handling.put(
          resolution,
          Counter.builder("reconcile.business.finding.handled")
              .description("Committed manual resolution transitions")
              .tag("resolution", resolution)
              .register(registry));
    for (ExecutorType type :
        Arrays.asList(ExecutorType.BUILTIN, ExecutorType.SCRIPT, ExecutorType.EXTENSION))
      executions.put(
          type,
          timer(
                  "reconcile.business.rule.execution",
                  "Local rule invocation attempts, excluding report persistence")
              .tag("executor_type", type.name())
              .register(registry));
  }

  /** 固定耗时桶覆盖实时到长等数窗口，不以动态分位数创建额外标签。 */
  private Timer.Builder timer(String name, String description) {
    return Timer.builder(name)
        .description(description)
        .serviceLevelObjectives(
            Duration.ofMillis(5),
            Duration.ofMillis(25),
            Duration.ofMillis(100),
            Duration.ofMillis(500),
            Duration.ofSeconds(1),
            Duration.ofSeconds(5),
            Duration.ofSeconds(15),
            Duration.ofSeconds(30),
            Duration.ofMinutes(1),
            Duration.ofMinutes(5),
            Duration.ofHours(1));
  }

  /** 构建有限枚举组合的索引，不包含用户提供的规则标识。 */
  private String checkKey(
      ValidationType type, ExecutorType executor, CheckStatus status, boolean required) {
    return type + ":" + executor + ":" + status + ":" + required;
  }

  /** 只允许在真实事务内登记回调，回滚和数据库自动重试不会增加业务成功指标。 */
  private void committed(Runnable action) {
    if (registry == null
        || !TransactionSynchronizationManager.isActualTransactionActive()
        || !TransactionSynchronizationManager.isSynchronizationActive()) return;
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          /** 提交后只写内存；监控失败不能覆盖已经成功的业务结果。 */
          @Override
          public void afterCommit() {
            safely(action);
          }
        });
  }

  /** 隔离监控后端运行异常，保留业务处理结果。 */
  private void safely(Runnable action) {
    try {
      action.run();
    } catch (RuntimeException ignored) {
      /* 指标不是业务事务的一部分。 */
    }
  }

  /** 登记单次业务事实；调用方必须在对应状态首次变化的分支中调用。 */
  public void event(ValidationType type, Event event) {
    add(type, event, 1);
  }

  /** 登记非负业务数量，用于一次缺失多侧的统计；枚举标签始终有界。 */
  public void add(ValidationType type, Event event, long count) {
    if (registry == null || count <= 0) return;
    committed(() -> events.get(type).get(event).increment(count));
  }

  /** 提交后登记阶段耗时；时钟回拨取零，绝不写入负时长。 */
  public void duration(ValidationType type, Phase phase, long millis) {
    committed(
        () -> durations.get(type).get(phase).record(Math.max(0, millis), TimeUnit.MILLISECONDS));
  }

  /** 所有数据和报告第一次齐全后的结论；超时后仍未补报告的实例不进入分母。 */
  public void completed(ValidationType type, String status, long millis) {
    if (!COMPLETED.contains(status)) return;
    committed(() -> completions.get(type + ":" + status).increment());
    duration(type, Phase.CASE_COMPLETION, millis);
  }

  /** 记录首次合法报告中的规则结果；取值在注册回调前固定，避免之后模型变动。 */
  public void check(
      ValidationType type, ExecutorType executor, boolean required, CheckResult result) {
    if (registry == null) return;
    String key = checkKey(type, executor, result.status, required);
    String cause =
        result.status == CheckStatus.ERROR && TIMEOUT_CAUSES.contains(result.reasonCode)
            ? result.reasonCode
            : null;
    committed(() -> checks.get(key).increment());
    if (cause != null) committed(() -> timeouts.get(type + ":" + cause).increment());
  }

  /** 仅处理状态变更时调用；保存备注或重复点击相同状态不增加计数。 */
  public void handled(String resolution) {
    if (handling.containsKey(resolution)) committed(() -> handling.get(resolution).increment());
  }

  /** 记录一次平台本地规则尝试；重试会再次计时，与去重后的业务结果计数区分。 */
  public void executed(ExecutorType executor, long nanos) {
    if (registry != null && executions.containsKey(executor))
      safely(() -> executions.get(executor).record(Math.max(0, nanos), TimeUnit.NANOSECONDS));
  }
}
