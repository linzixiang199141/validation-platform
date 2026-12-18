package io.reconcile.engine.operator;

import static io.reconcile.engine.operator.RuleValues.*;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.math.BigDecimal;

/** 对已到达明细数组执行的默认聚合目录；不查询业务库或隐式等待跨消息窗口。 */
final class BuiltinAggregates {
  /** 默认目录不创建实例。 */
  private BuiltinAggregates() {}
  /** 安装计数、求和、按键集合化三种能力。 */
  static void register(RuleOperatorRegistry registry) {
    registry.registerAggregate(
        BuiltinOperatorCode.COUNT.name(), (data, spec) -> IntNode.valueOf(data.size()));
    registry.registerAggregate(BuiltinOperatorCode.SUM.name(), BuiltinAggregates::sum);
    registry.registerAggregate(BuiltinOperatorCode.KEYED_SET.name(), BuiltinAggregates::keyedSet);
    registry.registerAggregate(
        BuiltinOperatorCode.ALL.name(), (data, spec) -> quantify(data, true));
    registry.registerAggregate(
        BuiltinOperatorCode.ANY.name(), (data, spec) -> quantify(data, false));
  }
  /** 累加指定明细字段，非数字不参与隐式转换。 */
  private static JsonNode sum(JsonNode data, JsonNode spec) {
    BigDecimal sum = BigDecimal.ZERO;
    for (JsonNode row : data) {
      JsonNode n = row.at(spec.path("itemPath").asText(""));
      if (n.isMissingNode()) throw new MissingRuleInputException("MISSING_ITEM_VALUE");
      sum = sum.add(number(n));
    }
    return DecimalNode.valueOf(sum);
  }
  /** 按明细键对齐，重复键明确拒绝而非静默覆盖。 */
  private static JsonNode keyedSet(JsonNode data, JsonNode spec) {
    ObjectNode result = JsonNodeFactory.instance.objectNode();
    for (JsonNode row : data) {
      JsonNode key = row.at(spec.path("keyPath").asText());
      if (key.isMissingNode() || key.isNull() || key.isContainerNode())
        throw new MissingRuleInputException("MISSING_ITEM_KEY");
      String k = ScalarKeyDigest.digest(key);
      if (result.has(k)) throw new MissingRuleInputException("DUPLICATE_ITEM_KEY");
      JsonNode v = row.at(spec.path("valuePath").asText(""));
      if (v.isMissingNode()) throw new MissingRuleInputException("MISSING_ITEM_VALUE");
      result.set(k, v);
    }
    return result;
  }
  /** 布尔量化，检查每个元素以防错误数据被短路隐藏；空数组不宣称质量通过。 */
  private static JsonNode quantify(JsonNode data, boolean all) {
    if (!data.isArray()) throw new MissingRuleInputException("ARRAY_REQUIRED");
    if (data.size() == 0) throw new MissingRuleInputException("EMPTY_QUANTIFIER_INPUT");
    boolean result = all;
    for (JsonNode item : data) {
      boolean value = bool(item);
      result = all ? result & value : result | value;
    }
    return BooleanNode.valueOf(result);
  }
}
