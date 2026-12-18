package io.reconcile;

import static org.junit.Assert.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.support.Json;
import io.reconcile.engine.RuleEngine;
import io.reconcile.engine.operator.AggregateOperator;
import io.reconcile.engine.operator.ComparisonOperator;
import io.reconcile.engine.operator.ExpressionOperator;
import io.reconcile.engine.operator.MissingRuleInputException;
import io.reconcile.engine.operator.OperatorDefinition;
import io.reconcile.engine.operator.RuleOperatorRegistry;
import io.reconcile.engine.operator.RuleValues;
import io.reconcile.engine.operator.ValueTransformer;
import io.reconcile.examples.PlatformSingleRulesExample;
import io.reconcile.server.config.RuleOperatorConfiguration;
import io.reconcile.server.controller.OperatorCatalogController;
import io.reconcile.server.schedule.PlatformWorker;
import io.reconcile.server.service.ValidationService;
import io.reconcile.store.Database;
import java.math.BigDecimal;
import java.util.*;
import org.junit.Test;
import org.springframework.context.annotation.*;

/** 算子扩展验证：实际 Spring 注册、平台持久化、兼容错误语义和输入边界。 */
public class RuleOperatorTest {
  /** 平台拥有的扩展 Bean，业务应用无需实现这些接口。 */
  @Configuration(proxyBeanMethods = false)
  @Import(RuleOperatorConfiguration.class)
  public static class Extensions {
    /** 平台枚举转换扩展，模拟新旧返回值统一到布尔类型。 */
    @Bean(name = "LIMIT_BOOLEAN")
    public ValueTransformer flag() {
      return (value, options) -> BooleanNode.valueOf("PASS".equals(value.asText()));
    }
    /** 平台绝对差距比较扩展，展示配置参数传递。 */
    @Bean(name = "LIMIT_DISTANCE")
    public ComparisonOperator distance() {
      return (a, b, p) ->
          RuleValues.number(a)
                  .subtract(RuleValues.number(b))
                  .abs()
                  .compareTo(RuleValues.number(p.path("distance")))
              <= 0;
    }
    /** 平台最大值表达式扩展，保持数字精度。 */
    @Bean(name = "LIMIT_MAX")
    public ExpressionOperator maximum() {
      return (a, b, p) -> DecimalNode.valueOf(RuleValues.number(a).max(RuleValues.number(b)));
    }
    /** 自定义中文目录由 Spring 装配并通过平台查询接口下发。 */
    @Bean
    public OperatorDefinition maximumDefinition() {
      return new OperatorDefinition(
          "LIMIT_MAX",
          "取较大次数",
          OperatorDefinition.Category.EXPRESSION,
          "返回两项次数中的较大值",
          "NUMBER, NUMBER",
          "NUMBER",
          Collections.emptyList(),
          true,
          OperatorDefinition.Origin.PLATFORM_EXTENSION);
    }
    /** 平台最大次数聚合扩展，接收框架校验过的数组。 */
    @Bean(name = "LIMIT_MAX_COUNT")
    public AggregateOperator maxCount() {
      return (rows, p) -> {
        if (rows.size() == 0) throw new MissingRuleInputException("EMPTY_LIMITS");
        BigDecimal max = RuleValues.number(rows.get(0));
        for (JsonNode row : rows) max = max.max(RuleValues.number(row));
        return DecimalNode.valueOf(max);
      };
    }
  }

  /** 将 JSON 参数编译为规则并通过真正的 RuleEngine 调用，包含异常统一转换。 */
  private CheckResult execute(RuleEngine engine, RuleMode mode, String params) {
    ValidationTask task = new ValidationTask();
    task.executor = new ExecutorSpec();
    task.deadlineAt = System.currentTimeMillis() + 5000;
    EvidenceEvent event = new EvidenceEvent();
    event.result = Json.read("{\"decision\":\"PASS\",\"count\":3}", JsonNode.class);
    task.results.put("CANDIDATE", event);
    CheckSpec rule = new CheckSpec();
    rule.checkId = "operator-check";
    rule.mode = mode;
    rule.params = Json.read(params, JsonNode.class);
    return engine.execute(task, rule);
  }

  /** 四种 SPI 都从 Spring Bean 名进入实际执行器，无需修改内置分支。 */
  @Test
  public void springBeansExtendAllFourOperatorFamilies() {
    try (AnnotationConfigApplicationContext context =
        new AnnotationConfigApplicationContext(Extensions.class)) {
      RuleEngine engine = new RuleEngine(context.getBean(RuleOperatorRegistry.class));
      OperatorDefinition definition =
          new OperatorCatalogController(context.getBean(RuleOperatorRegistry.class))
              .catalog("admin").stream().filter(d -> d.name.equals("LIMIT_MAX")).findFirst().get();
      assertEquals("取较大次数", definition.displayName);
      assertEquals(OperatorDefinition.Origin.PLATFORM_EXTENSION, definition.origin);
      assertEquals(
          CheckStatus.PASS,
          execute(
                  engine,
                  RuleMode.FIELD_COMPARE,
                  "{\"left\":{\"path\":\"/results/CANDIDATE/result/decision\",\"transform\":\"LIMIT_BOOLEAN\"},\"right\":{\"literal\":true}}")
              .status);
      assertEquals(
          CheckStatus.PASS,
          execute(
                  engine,
                  RuleMode.FIELD_COMPARE,
                  "{\"left\":{\"literal\":3},\"right\":{\"literal\":4},\"operator\":\"LIMIT_DISTANCE\",\"distance\":1}")
              .status);
      assertEquals(
          CheckStatus.PASS,
          execute(
                  engine,
                  RuleMode.ASSERTION,
                  "{\"assertion\":{\"op\":\"EQUAL\",\"args\":[{\"op\":\"LIMIT_MAX\",\"args\":[{\"literal\":2},{\"literal\":5}]},{\"literal\":5}]}}")
              .status);
      assertEquals(
          CheckStatus.PASS,
          execute(
                  engine,
                  RuleMode.AGGREGATE_COMPARE,
                  "{\"left\":{\"source\":{\"literal\":[1,3]},\"aggregate\":\"LIMIT_MAX_COUNT\"},\"right\":{\"source\":{\"literal\":[3,2]},\"aggregate\":\"LIMIT_MAX_COUNT\"}}")
              .status);
    }
  }

  /** 扩展算子经过平台后台任务执行并自动写结果；正确与错误次数均有实际验证。 */
  @Test
  public void platformWorkerPersistsExtendedComparison() throws Exception {
    RuleOperatorRegistry registry = new RuleOperatorRegistry();
    registry.registerComparison(
        "LIMIT_DISTANCE",
        (a, b, p) ->
            RuleValues.number(a).subtract(RuleValues.number(b)).abs().compareTo(BigDecimal.ONE)
                <= 0);
    Database db = PlatformTest.database();
    ValidationService service = new ValidationService(db);
    ScenePlan plan = PlatformSingleRulesExample.platformPlan();
    plan.checks.clear();
    CheckSpec rule = new CheckSpec();
    rule.checkId = "distance";
    rule.mode = RuleMode.FIELD_COMPARE;
    rule.params =
        Json.read(
            "{\"left\":{\"path\":\"/results/CANDIDATE/result/count\"},\"right\":{\"literal\":3},\"operator\":\"LIMIT_DISTANCE\"}",
            JsonNode.class);
    plan.checks.add(rule);
    service.registerScene("admin", plan);
    try (PlatformWorker worker = new PlatformWorker(db, service, registry)) {
      worker.start();
      for (int count : new int[] {3, 7}) {
        EvidenceEvent event = new EvidenceEvent();
        event.appId = plan.appId;
        event.sceneId = plan.sceneId;
        event.planId = plan.planId;
        event.runId = "operator-test";
        event.matchKey = "limit-" + count;
        event.side = "CANDIDATE";
        event.eventId = UUID.randomUUID().toString();
        event.observedAt = System.currentTimeMillis();
        event.result = Json.tree(Collections.singletonMap("count", count));
        Receipt receipt = service.submitEvidence(plan.appId, event);
        CaseView view = service.queryCase(plan.appId, receipt.id);
        long deadline = System.currentTimeMillis() + 5000;
        while ("WAIT".equals(view.status) && System.currentTimeMillis() < deadline) {
          Thread.sleep(20);
          view = service.queryCase(plan.appId, receipt.id);
        }
        assertEquals(count == 3 ? "PASS" : "DIFF", view.status);
        CheckResult result = view.tasks.values().iterator().next().report.checks.get(0);
        assertEquals(count, result.actual.asInt());
        assertEquals(3, result.expected.asInt());
        assertEquals(count != 3, service.queryFinding(plan.appId, receipt.id) != null);
      }
    }
  }

  /** 不允许同类重名、空实现或引擎启动后修改目录，跨目录同名则互不影响。 */
  @Test
  public void registryRejectsDuplicateNullAndLateRegistration() {
    RuleOperatorRegistry registry = new RuleOperatorRegistry();
    assertThrows(
        IllegalArgumentException.class,
        () -> registry.registerComparison("EQUAL", (a, b, p) -> true));
    assertThrows(NullPointerException.class, () -> registry.registerComparison("NULL", null));
    registry.registerComparison("CUSTOM", (a, b, p) -> true);
    registry.registerTransformer("CUSTOM", (v, p) -> v);
    new RuleEngine(registry);
    assertThrows(
        IllegalStateException.class, () -> registry.registerAggregate("LATE", (a, p) -> a));
  }

  /** 未注册或抛异常的算子是 ERROR，缺输入是 UNCOMPARABLE；不允许错误算子输出被当成通过。 */
  @Test
  public void extensionFailuresHaveStableResultSemantics() {
    RuleOperatorRegistry registry = new RuleOperatorRegistry();
    registry.registerTransformer(
        "MISSING",
        (v, p) -> {
          throw new MissingRuleInputException("NO_SNAPSHOT");
        });
    registry.registerTransformer("NULL", (v, p) -> null);
    registry.registerComparison(
        "BROKEN",
        (a, b, p) -> {
          throw new IllegalStateException("broken");
        });
    RuleEngine engine = new RuleEngine(registry);
    for (String op : Arrays.asList("UNKNOWN", "BROKEN"))
      assertEquals(
          CheckStatus.ERROR,
          execute(
                  engine,
                  RuleMode.FIELD_COMPARE,
                  "{\"left\":{\"literal\":1},\"right\":{\"literal\":1},\"operator\":\""
                      + op
                      + "\"}")
              .status);
    assertEquals(
        CheckStatus.UNCOMPARABLE,
        execute(
                engine,
                RuleMode.FIELD_COMPARE,
                "{\"left\":{\"path\":\"/results/CANDIDATE/result/count\",\"transform\":\"MISSING\"},\"right\":{\"literal\":1}}")
            .status);
    assertEquals(
        CheckStatus.ERROR,
        execute(
                engine,
                RuleMode.FIELD_COMPARE,
                "{\"left\":{\"path\":\"/results/CANDIDATE/result/count\",\"transform\":\"NULL\"},\"right\":{\"literal\":1}}")
            .status);
  }

  /** 新算子同样受集合大小上限约束；超过上限时不能进入扩展代码。 */
  @Test
  public void customAggregateCannotBypassInputLimit() {
    RuleOperatorRegistry registry = new RuleOperatorRegistry();
    java.util.concurrent.atomic.AtomicBoolean called =
        new java.util.concurrent.atomic.AtomicBoolean();
    registry.registerAggregate(
        "CUSTOM",
        (a, p) -> {
          called.set(true);
          return IntNode.valueOf(1);
        });
    Map<String, Object> side = new LinkedHashMap<>();
    side.put("source", Collections.singletonMap("literal", Collections.nCopies(10001, 1)));
    side.put("aggregate", "CUSTOM");
    Map<String, Object> params = new LinkedHashMap<>();
    params.put("left", side);
    params.put("right", side);
    assertEquals(
        CheckStatus.ERROR,
        execute(new RuleEngine(registry), RuleMode.AGGREGATE_COMPARE, Json.write(params)).status);
    assertFalse(called.get());
  }

  /** 提取后的默认转换/聚合/完整性保持原语义，包括重复明细键和类型不匹配。 */
  @Test
  public void builtinHandlersRetainBoundaries() {
    RuleEngine engine = new RuleEngine();
    assertEquals(
        CheckStatus.PASS,
        execute(
                engine,
                RuleMode.FIELD_COMPARE,
                "{\"left\":{\"path\":\"/results/CANDIDATE/result/count\",\"transform\":\"STRING\"},\"right\":{\"literal\":\"3\"}}")
            .status);
    assertEquals(
        CheckStatus.PASS,
        execute(engine, RuleMode.COMPLETENESS, "{\"sides\":[\"CANDIDATE\"]}").status);
    assertEquals(
        CheckStatus.FAIL,
        execute(engine, RuleMode.COMPLETENESS, "{\"sides\":[\"BASELINE\",\"CANDIDATE\"]}").status);
    assertEquals(
        CheckStatus.UNCOMPARABLE,
        execute(
                engine,
                RuleMode.AGGREGATE_COMPARE,
                "{\"left\":{\"source\":{\"literal\":[{\"id\":1},{\"id\":1}]},\"aggregate\":\"KEYED_SET\",\"keyPath\":\"/id\"},\"right\":{}}")
            .status);
  }
}
