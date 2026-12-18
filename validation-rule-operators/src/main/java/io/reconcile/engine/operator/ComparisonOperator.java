package io.reconcile.engine.operator;

import com.fasterxml.jackson.databind.JsonNode;

/** 比较算子扩展；接收已解析的左右值和规则参数，以布尔值表达是否满足约束。 普通业务采集 SDK 不依赖此接口。 */
@FunctionalInterface
public interface ComparisonOperator {
  /** 执行只读运算；输入不足抛出 MissingRuleInputException，非法参数抛出 IllegalArgumentException；不得返回 Java null。 */
  boolean compare(JsonNode left, JsonNode right, JsonNode options);
}
