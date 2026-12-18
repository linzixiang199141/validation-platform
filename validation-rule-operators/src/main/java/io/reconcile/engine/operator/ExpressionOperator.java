package io.reconcile.engine.operator;

import com.fasterxml.jackson.databind.JsonNode;

/** 二元表达式算子扩展；两个操作数已经递归求值，返回 JSON 值供上层表达式组合。 普通业务采集 SDK 不依赖此接口。 */
@FunctionalInterface
public interface ExpressionOperator {
  /** 执行只读运算；输入不足抛出 MissingRuleInputException，非法参数抛出 IllegalArgumentException；不得返回 Java null。 */
  JsonNode evaluate(JsonNode left, JsonNode right, JsonNode options);
}
