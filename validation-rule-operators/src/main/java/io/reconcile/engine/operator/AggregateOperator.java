package io.reconcile.engine.operator;

import com.fasterxml.jackson.databind.JsonNode;

/** 集合算子扩展；输入已检查为最多一万条的数组，参数包含明细取值路径。 普通业务采集 SDK 不依赖此接口。 */
@FunctionalInterface
public interface AggregateOperator {
  /** 执行只读运算；输入不足抛出 MissingRuleInputException，非法参数抛出 IllegalArgumentException；不得返回 Java null。 */
  JsonNode aggregate(JsonNode rows, JsonNode options);
}
