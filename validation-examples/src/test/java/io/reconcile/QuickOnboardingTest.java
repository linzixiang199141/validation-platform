package io.reconcile;

import static org.junit.Assert.*;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.support.Json;
import io.reconcile.designer.DesignService;
import io.reconcile.designer.model.DesignModels.*;
import io.reconcile.engine.operator.RuleOperatorRegistry;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Collections;
import org.junit.Test;

/** 前端向导生成协议与 Java 真实采集生成器、关联键和规则执行器之间的契约测试。 */
public class QuickOnboardingTest {
  /** 与 Vue 测试读取同一份生成物，防止前后端各自构造不同的演示数据。 */
  private Design draft() throws Exception {
    return Json.read(new String(Files.readAllBytes(Paths.get(
        "../validation-console-vue/tests/fixtures/quick-pair.json")), StandardCharsets.UTF_8), Design.class);
  }

  /** 创建与工作台相同的真实内置规则设计服务，不向业务系统发起回调。 */
  private DesignService service() { return new DesignService(new RuleOperatorRegistry(), Collections.emptyMap()); }

  /** 字段名称不同仍正确关联；生成物由后端填充计划等共享维度。 */
  @Test public void generatedPairRunsOnRealEngine() throws Exception {
    Preview preview = service().preview(draft());
    assertTrue(preview.errors.toString(), preview.valid);
    assertEquals(2, preview.reconcile.path("bindings").size());
    Trial trial = preview.trials.get(0);
    assertEquals(trial.matchKeys.get("BASELINE"), trial.matchKeys.get("CANDIDATE"));
    assertEquals(CheckStatus.PASS, trial.checks.get(0).status);
    assertEquals("trade-target", preview.plan.sources.get("CANDIDATE"));
    assertEquals("quick-test", preview.reconcile.path("bindings").get(0).path("planId").asText());
  }

  /** 样例预期必须兑现；字段路径合法不代表规则满足业务认定。 */
  @Test public void unexpectedDifferenceBlocksPublication() throws Exception {
    Design d = draft();
    ((ObjectNode)d.points.get(1).sample.path("result")).put("pass", false);
    d.fixtures.get(0).samples.put("CANDIDATE", d.points.get(1).sample);
    Preview preview = service().preview(d);
    assertFalse(preview.valid);
    assertFalse(preview.errors.isEmpty());
    assertEquals(CheckStatus.FAIL, preview.trials.get(0).checks.get(0).status);
  }

  /** 应当发现差异的反例也可发布，预期 FAIL 与配置错误区别对待。 */
  @Test public void expectedDifferenceIsAValidNegativeFixture() throws Exception {
    Design d = draft();
    ((ObjectNode)d.points.get(1).sample.path("result")).put("pass", false);
    d.fixtures.get(0).samples.put("CANDIDATE", d.points.get(1).sample);
    d.fixtures.get(0).expected.put("CHECK_1", CheckStatus.FAIL);
    Preview preview = service().preview(d);
    assertTrue(preview.errors.toString(), preview.valid);
  }

  /** 输入看似可比但关联业务不同，后端应阻止错误归组的接入配置。 */
  @Test public void differentBusinessKeysAreNotAccepted() throws Exception {
    Design d = draft();
    ((ObjectNode)d.points.get(1).sample.path("args").get(0)).put("requestId", "another-request");
    Preview preview = service().preview(d);
    assertFalse(preview.valid);
  }

  /** 单边只上传真实结果，用平台规则与常量验证，不捏造 BASELINE。 */
  @Test public void singleSideUsesPlatformValidation() throws Exception {
    Design d = draft();
    d.plan.validationType = ValidationType.SINGLE_VALIDATE;
    d.points.remove(0);
    d.fixtures.get(0).samples.remove("BASELINE");
    ((ObjectNode)d.plan.checks.get(0).params).set("right", Json.tree(Collections.singletonMap("literal", true)));
    Preview preview = service().preview(d);
    assertTrue(preview.errors.toString(), preview.valid);
    assertEquals(1, preview.plan.sources.size());
    assertEquals(CheckStatus.PASS, preview.trials.get(0).checks.get(0).status);
  }
}
