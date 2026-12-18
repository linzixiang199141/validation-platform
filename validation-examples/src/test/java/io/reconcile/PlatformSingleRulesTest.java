package io.reconcile;

import static org.junit.Assert.*;

import io.reconcile.api.model.Models.*;
import io.reconcile.examples.PlatformSingleRulesExample;
import io.reconcile.server.schedule.PlatformWorker;
import io.reconcile.server.service.ValidationService;
import io.reconcile.store.Database;
import org.junit.Test;

/** 验证单边规则完全由平台加载、执行并保存结果，业务只经过 Collector 上报快照。 */
public class PlatformSingleRulesTest {
  /** 同一平台计划分别识别正确拒绝、错误放行和缺失依据，检查标准任务归属与差异记录。 */
  @Test
  public void platformOwnsSingleSideValidationAndFinding() throws Exception {
    Database db = PlatformTest.database();
    ValidationService platform = new ValidationService(db);
    platform.registerScene("admin", PlatformSingleRulesExample.platformPlan());
    try (PlatformWorker worker = new PlatformWorker(db, platform)) {
      worker.start();
      CaseView correct = PlatformSingleRulesExample.collectAndAwait(platform, false, true);
      CaseView incorrect = PlatformSingleRulesExample.collectAndAwait(platform, true, true);
      CaseView incomplete = PlatformSingleRulesExample.collectAndAwait(platform, false, false);
      assertEquals("PASS", correct.status);
      assertEquals("DIFF", incorrect.status);
      assertEquals("UNCOMPARABLE", incomplete.status);
      assertNull(platform.queryFinding("trade-source", correct.caseId));
      assertNotNull(platform.queryFinding("trade-source", incorrect.caseId));
      assertNotNull(platform.queryFinding("trade-source", incomplete.caseId));
      assertEquals(1, incorrect.tasks.size());
      TaskState task = incorrect.tasks.values().iterator().next();
      assertEquals("platform", task.task.principal);
      assertEquals(ExecutorType.BUILTIN, task.task.executor.type);
      assertEquals(CheckStatus.FAIL, task.report.checks.get(0).status);
    }
  }
}
