package io.reconcile;

import static io.reconcile.PlatformMonitoringTest.value;
import static org.junit.Assert.*;

import io.reconcile.api.model.Models.*;
import io.reconcile.api.support.Json;
import io.reconcile.remotecompat.LimitExample;
import io.reconcile.server.monitoring.*;
import io.reconcile.server.schedule.*;
import io.reconcile.server.service.ValidationService;
import java.sql.Statement;
import java.util.*;
import java.util.concurrent.*;
import org.junit.Test;

/** 隔离 H2 验证实际业务状态与指标的一致性；无需业务数据库、消息 Broker 或外部监控服务。 */
public class BusinessMetricsTest {
  /** 创建真实事务服务，复用固定时钟并安装指定验证计划。 */
  private PlatformTest platform(PlatformMetrics metrics, ValidationType type) {
    PlatformTest p = new PlatformTest();
    p.setup();
    p.service.setOperationalMetrics(metrics);
    ScenePlan plan = LimitExample.plan("unused");
    plan.validationType = type;
    if (type == ValidationType.PAIR_COMPARE) plan.sources.put("BASELINE", plan.appId);
    if (type == ValidationType.OBSERVE_ONLY) plan.checks.clear();
    p.service.registerScene("admin", plan);
    return p;
  }

  /** 读取指定验证类型的去重事件计数。 */
  private double count(PlatformMetrics m, String event, ValidationType type) {
    return value(m, "reconcile_business_" + event + "_total", "validation_type=\"" + type + "\"");
  }

  /** 重复事件、换事件编号的同侧重发、重复声明均不再次收齐或完成观测实例。 */
  @Test
  public void observeOnlyIsOnceEvenForNewEventIdAndDeclaration() {
    try (PlatformMetrics m = new PlatformMetrics(true)) {
      PlatformTest p = platform(m, ValidationType.OBSERVE_ONLY);
      EvidenceEvent e = LimitExample.evidence("private-key", "PASS");
      p.service.openCase(e.appId, e);
      e.eventId = UUID.randomUUID().toString();
      p.service.submitEvidence(e.appId, e);
      p.service.submitEvidence(e.appId, e);
      e.eventId = UUID.randomUUID().toString();
      p.service.submitEvidence(e.appId, e);
      e.eventId = UUID.randomUUID().toString();
      p.service.openCase(e.appId, e);
      for (String metric : Arrays.asList("case_created", "evidence_accepted", "case_ready"))
        assertEquals(metric, 1, count(m, metric, ValidationType.OBSERVE_ONLY), 0);
      assertEquals(
          1,
          value(
              m,
              "reconcile_business_case_completed_total",
              "validation_type=\"OBSERVE_ONLY\"",
              "status=\"OBSERVED\""),
          0);
      assertEquals(0, count(m, "task_created", ValidationType.OBSERVE_ONLY), 0);
      assertFalse(m.scrape().contains("private-key"));
      assertFalse(m.scrape().contains(e.sceneId));
      assertEquals(
          1, value(m, "reconcile_platform_result_changes_total", "status=\"OBSERVED\""), 0);
    }
  }

  /** 双边等数超时只记一次；补齐记录恢复但在校验报告到齐前不增加完成量。 */
  @Test
  public void missingEvidenceRecoveryAndFinalCompletion() {
    try (PlatformMetrics m = new PlatformMetrics(true)) {
      PlatformTest p = platform(m, ValidationType.PAIR_COMPARE);
      EvidenceEvent e = LimitExample.evidence("pair", "PASS");
      String id = p.service.openCase(e.appId, e).id;
      CaseView cv = p.service.queryCase(e.appId, id);
      p.now.set(cv.deadlineAt - 1);
      p.service.expireCase(id, p.now.get());
      assertEquals(0, count(m, "case_timeout", ValidationType.PAIR_COMPARE), 0);
      p.now.set(cv.deadlineAt + 100);
      p.service.expireCase(id, p.now.get());
      p.service.expireCase(id, p.now.get());
      // 在进程服务重建后仍由数据库 MISSING 状态保证检查幂等。
      ValidationService restarted = new ValidationService(p.db, p.now::get);
      restarted.setOperationalMetrics(m);
      restarted.expireCase(id, p.now.get());
      assertEquals(1, count(m, "case_timeout", ValidationType.PAIR_COMPARE), 0);
      assertEquals(2, count(m, "missing_sides", ValidationType.PAIR_COMPARE), 0);
      e.eventId = UUID.randomUUID().toString();
      p.service.submitEvidence(e.appId, e);
      assertEquals(0, count(m, "case_ready", ValidationType.PAIR_COMPARE), 0);
      e.eventId = UUID.randomUUID().toString();
      e.side = "BASELINE";
      p.service.submitEvidence(e.appId, e);
      p.service.submitEvidence(e.appId, e);
      assertEquals(2, count(m, "evidence_late", ValidationType.PAIR_COMPARE), 0);
      assertEquals(1, count(m, "case_late_recovery", ValidationType.PAIR_COMPARE), 0);
      assertEquals(1, count(m, "case_ready_late", ValidationType.PAIR_COMPARE), 0);
      assertEquals(
          0,
          value(
              m,
              "reconcile_business_case_completed_total",
              "validation_type=\"PAIR_COMPARE\"",
              "status=\"MATCH\""),
          0);
      cv = p.service.queryCase(e.appId, id);
      p.all(cv, CheckStatus.PASS);
      p.all(cv, CheckStatus.PASS);
      assertEquals(
          1,
          value(
              m,
              "reconcile_business_case_completed_total",
              "validation_type=\"PAIR_COMPARE\"",
              "status=\"MATCH\""),
          0);
      assertEquals(1, count(m, "finding_created", ValidationType.PAIR_COMPARE), 0);
      assertEquals("OPEN", p.service.queryFinding(e.appId, id).resolution);
      assertEquals(
          0.1,
          value(
              m,
              "reconcile_business_stage_duration_seconds_sum",
              "validation_type=\"PAIR_COMPARE\"",
              "phase=\"CASE_DEADLINE_LAG\""),
          0.001);
      assertEquals(
          30.1,
          value(
              m,
              "reconcile_business_stage_duration_seconds_sum",
              "validation_type=\"PAIR_COMPARE\"",
              "phase=\"EVIDENCE_WAIT\""),
          0.001);
    }
  }

  /** 到期检查延迟时补齐也能识别迟到，但不伪造已经执行的超时判定和恢复。 */
  @Test
  public void lateArrivalWithoutDeadlineCheckIsNotRecovery() {
    try (PlatformMetrics m = new PlatformMetrics(true)) {
      PlatformTest p = platform(m, ValidationType.SINGLE_VALIDATE);
      EvidenceEvent e = LimitExample.evidence("late", "PASS");
      String id = p.service.openCase(e.appId, e).id;
      p.now.addAndGet(31000);
      e.eventId = UUID.randomUUID().toString();
      p.service.submitEvidence(e.appId, e);
      p.service.expireCase(id, p.now.get());
      assertEquals(1, count(m, "case_ready_late", ValidationType.SINGLE_VALIDATE), 0);
      assertEquals(0, count(m, "case_timeout", ValidationType.SINGLE_VALIDATE), 0);
      assertEquals(0, count(m, "case_late_recovery", ValidationType.SINGLE_VALIDATE), 0);
    }
  }

  /** 任务超时可被迟到报告恢复；报告重投不重复计规则结果、完成量及任务时长。 */
  @Test
  public void taskDeadlineAndLateReportsHaveDistinctCounters() {
    try (PlatformMetrics m = new PlatformMetrics(true)) {
      PlatformTest p = platform(m, ValidationType.SINGLE_VALIDATE);
      CaseView cv = p.submit("PASS");
      p.now.addAndGet(6000);
      for (TaskState task : cv.tasks.values()) {
        p.service.expireTask(task.task.taskId, p.now.get());
        p.service.expireTask(task.task.taskId, p.now.get());
      }
      assertEquals(2, count(m, "task_timeout", ValidationType.SINGLE_VALIDATE), 0);
      assertEquals(
          0,
          value(
              m,
              "reconcile_business_case_completed_total",
              "validation_type=\"SINGLE_VALIDATE\"",
              "status=\"ERROR\""),
          0);
      p.all(cv, CheckStatus.PASS);
      p.all(cv, CheckStatus.PASS);
      assertEquals(2, count(m, "task_reported", ValidationType.SINGLE_VALIDATE), 0);
      assertEquals(2, count(m, "task_late_recovery", ValidationType.SINGLE_VALIDATE), 0);
      assertEquals(2, count(m, "task_report_late", ValidationType.SINGLE_VALIDATE), 0);
      assertEquals(
          1,
          value(
              m,
              "reconcile_business_case_completed_total",
              "validation_type=\"SINGLE_VALIDATE\"",
              "status=\"PASS\""),
          0);
      assertEquals(
          2,
          value(
              m,
              "reconcile_business_stage_duration_seconds_count",
              "validation_type=\"SINGLE_VALIDATE\"",
              "phase=\"TASK_REPORT\""),
          0);
      assertEquals(
          1,
          value(
              m,
              "reconcile_business_check_results_total",
              "validation_type=\"SINGLE_VALIDATE\"",
              "executor_type=\"BUILTIN\"",
              "status=\"PASS\"",
              "required=\"true\""),
          0);
    }
  }

  /** 只认可 ERROR 加固定超时原因；不把自定义原因写入标签。 */
  @Test
  public void ruleTimeoutReasonsAreBoundedAndReportsDeduplicated() {
    try (PlatformMetrics m = new PlatformMetrics(true)) {
      PlatformTest p = platform(m, ValidationType.SINGLE_VALIDATE);
      CaseView cv = p.submit("PASS");
      for (TaskState task : cv.tasks.values()) {
        ValidationReport report = p.report(task.task, CheckStatus.ERROR);
        report.checks.get(0).reasonCode = "SCRIPT_TIMEOUT";
        p.service.reportValidation(task.task.principal, report);
        p.service.reportValidation(task.task.principal, report);
      }
      assertEquals(
          2,
          value(
              m,
              "reconcile_business_rule_timeouts_total",
              "validation_type=\"SINGLE_VALIDATE\"",
              "cause=\"SCRIPT_TIMEOUT\""),
          0);
      assertEquals(
          1,
          value(
              m,
              "reconcile_business_case_completed_total",
              "validation_type=\"SINGLE_VALIDATE\"",
              "status=\"ERROR\""),
          0);
      cv = p.submit("PASS");
      for (TaskState task : cv.tasks.values()) {
        ValidationReport report = p.report(task.task, CheckStatus.ERROR);
        report.checks.get(0).reasonCode = "private-unbounded-error";
        p.service.reportValidation(task.task.principal, report);
      }
      assertFalse(m.scrape().contains("private-unbounded-error"));
    }
  }

  /** 人工处理按状态变更计数；重复备注不增加，后续不同异常导致重开单独可见。 */
  @Test
  public void findingHandlingAndReopenAreStateTransitions() {
    try (PlatformMetrics m = new PlatformMetrics(true)) {
      PlatformTest p = platform(m, ValidationType.SINGLE_VALIDATE);
      CaseView cv = p.submit("PASS");
      p.now.addAndGet(6000);
      for (TaskState task : cv.tasks.values()) p.service.expireTask(task.task.taskId, p.now.get());
      Handling h = new Handling();
      h.caseId = cv.caseId;
      h.resolution = "EXPECTED";
      h.note = "已确认预期";
      p.service.handleFinding(cv.appId, h);
      p.service.handleFinding(cv.appId, h);
      assertEquals(
          1, value(m, "reconcile_business_finding_handled_total", "resolution=\"EXPECTED\""), 0);
      p.all(cv, CheckStatus.FAIL);
      assertEquals("OPEN", p.service.queryFinding(cv.appId, cv.caseId).resolution);
      assertEquals(1, count(m, "finding_created", ValidationType.SINGLE_VALIDATE), 0);
      assertEquals(1, count(m, "finding_reopened", ValidationType.SINGLE_VALIDATE), 0);
      h.resolution = "FIXED";
      try {
        p.service.handleFinding(cv.appId, h);
        fail("passing revalidation required");
      } catch (IllegalArgumentException expected) {
      }
      assertEquals(
          0, value(m, "reconcile_business_finding_handled_total", "resolution=\"FIXED\""), 0);
    }
  }

  /** H2 注入最终写失败，已登记的全部业务回调都应丢弃，原消息仍可重试。 */
  @Test
  public void rollbackDoesNotRecordBusinessFacts() {
    try (PlatformMetrics m = new PlatformMetrics(true)) {
      PlatformTest p = platform(m, ValidationType.SINGLE_VALIDATE);
      p.db.tx(
          c -> {
            try (Statement s = c.createStatement()) {
              s.execute(
                  "CREATE TRIGGER reject_business_update BEFORE UPDATE ON validation_case FOR EACH ROW CALL 'io.reconcile.PlatformMonitoringTest$RejectCaseUpdate'");
            }
            return null;
          });
      EvidenceEvent e = LimitExample.evidence("rollback", "PASS");
      try {
        p.service.submitEvidence(e.appId, e);
        fail("rollback expected");
      } catch (RuntimeException expected) {
      }
      for (String event :
          Arrays.asList("case_created", "case_ready", "evidence_accepted", "task_created"))
        assertEquals(0, count(m, event, ValidationType.SINGLE_VALIDATE), 0);
      p.db.tx(
          c -> {
            try (Statement s = c.createStatement()) {
              s.execute("DROP TRIGGER reject_business_update");
            }
            return null;
          });
      p.service.submitEvidence(e.appId, e);
      assertEquals(1, count(m, "case_created", ValidationType.SINGLE_VALIDATE), 0);
    }
  }

  /** 不同事件编号并发提交相同一侧快照，只入库一次，不依赖内存幂等集合。 */
  @Test
  public void concurrentEvidenceCountsOnlyNewSide() throws Exception {
    try (PlatformMetrics m = new PlatformMetrics(true)) {
      PlatformTest p = platform(m, ValidationType.SINGLE_VALIDATE);
      EvidenceEvent source = LimitExample.evidence("parallel", "PASS");
      ExecutorService executor = Executors.newFixedThreadPool(4);
      try {
        List<Future<Receipt>> futures = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
          EvidenceEvent e = Json.copy(source, EvidenceEvent.class);
          e.eventId = UUID.randomUUID().toString();
          futures.add(executor.submit(() -> p.service.submitEvidence(e.appId, e)));
        }
        for (Future<Receipt> future : futures) future.get(20, TimeUnit.SECONDS);
      } finally {
        executor.shutdownNow();
      }
      assertEquals(1, count(m, "case_created", ValidationType.SINGLE_VALIDATE), 0);
      assertEquals(1, count(m, "evidence_accepted", ValidationType.SINGLE_VALIDATE), 0);
      assertEquals(1, count(m, "case_ready", ValidationType.SINGLE_VALIDATE), 0);
    }
  }

  /** 真实 Worker 通过内部调度入口执行平台规则，重投跳过时不增加纯执行计时。 */
  @Test
  public void workerTimesOnlyActualRuleInvocation() throws Exception {
    try (PlatformMetrics m = new PlatformMetrics(true)) {
      PlatformTest p = platform(m, ValidationType.SINGLE_VALIDATE);
      p.now.addAndGet(60000);
      CaseView cv = p.submit("PASS");
      ValidationTask task =
          cv.tasks.values().stream()
              .map(t -> t.task)
              .filter(t -> t.executor.type == ExecutorType.BUILTIN)
              .findFirst()
              .get();
      ScheduledWork work = new ScheduledWork();
      work.kind = ScheduledWork.Kind.DISPATCH;
      work.caseId = cv.caseId;
      work.taskId = task.taskId;
      work.eventId = "dispatch:" + task.taskId;
      work.executeAt = p.now.get();
      try (PlatformWorker worker = new PlatformWorker(p.db, p.service)) {
        worker.consumeScheduled(work, p.now.get());
        worker.consumeScheduled(work, p.now.get());
      }
      assertEquals(
          1,
          value(m, "reconcile_business_rule_execution_seconds_count", "executor_type=\"BUILTIN\""),
          0);
      assertEquals(1, count(m, "task_reported", ValidationType.SINGLE_VALIDATE), 0);
    }
  }
}
