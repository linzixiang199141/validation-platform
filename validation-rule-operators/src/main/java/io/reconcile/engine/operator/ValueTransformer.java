package io.reconcile.engine.operator;

import com.fasterxml.jackson.databind.JsonNode;

/** 字段转换扩展；仅由平台部署，参数为当前取值配置，必须无共享可变状态。 普通业务采集 SDK 不依赖此接口。 */
@FunctionalInterface
public interface ValueTransformer {
  /** 执行只读运算；输入不足抛出 MissingRuleInputException，非法参数抛出 IllegalArgumentException；不得返回 Java null。 */
  JsonNode transform(JsonNode value, JsonNode options);
}
