package io.reconcile.engine.operator;

import static org.junit.Assert.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.*;
import java.math.BigDecimal;
import org.junit.Test;

/** 仅携带 Jackson 和算子模块验证独立使用，不加载任务协议、Spring、SDK 或存储。 */
public class StandaloneOperatorsTest {
  /** 在纯算子 classpath 中完成限次计算及比较，结果不包含平台实例状态。 */
  @Test
  public void calculatesLimitWithoutPlatform() {
    RuleOperatorRegistry registry = new RuleOperatorRegistry().freeze();
    JsonNode options = JsonNodeFactory.instance.objectNode();
    JsonNode total =
        registry.expression("ADD").evaluate(IntNode.valueOf(3), IntNode.valueOf(1), options);
    assertEquals(new BigDecimal("4"), total.decimalValue());
    assertFalse(registry.comparison("LTE").compare(total, IntNode.valueOf(3), options));
    assertThrows(
        ClassNotFoundException.class, () -> Class.forName("io.reconcile.api.model.Models"));
    assertThrows(
        ClassNotFoundException.class,
        () -> Class.forName("org.springframework.context.ApplicationContext"));
    assertThrows(
        ClassNotFoundException.class, () -> Class.forName("io.reconcile.sdk.capture.Collector"));
  }

  /** 聚合键保留 JSON 类型区别，相同键重复时仍明确报告无法比较。 */
  @Test
  public void keyedAggregationPreservesIdentityAndDuplicates() throws Exception {
    RuleOperatorRegistry registry = new RuleOperatorRegistry().freeze();
    ObjectMapper mapper = new ObjectMapper();
    JsonNode options = mapper.readTree("{\"keyPath\":\"/id\",\"valuePath\":\"/count\"}");
    JsonNode rows = mapper.readTree("[{\"id\":1,\"count\":3},{\"id\":\"1\",\"count\":4}]");
    JsonNode result = registry.aggregate("KEYED_SET").aggregate(rows, options);
    assertEquals(2, result.size());
    assertEquals(3, result.get(ScalarKeyDigest.digest(IntNode.valueOf(1))).asInt());
    JsonNode duplicate = mapper.readTree("[{\"id\":1,\"count\":3},{\"id\":1,\"count\":4}]");
    assertThrows(
        MissingRuleInputException.class,
        () -> registry.aggregate("KEYED_SET").aggregate(duplicate, options));
  }
}
