package io.reconcile.engine.operator;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.math.BigDecimal;

/** 默认字段转换目录；缺失映射和错误数字均返回无法比较语义。 */
final class BuiltinTransformers {
  /** 默认目录不创建实例。 */
  private BuiltinTransformers() {}
  /** 将稳定配置名称映射到独立转换方法。 */
  static void register(RuleOperatorRegistry registry) {
    registry.registerTransformer(BuiltinOperatorCode.DECIMAL.name(), BuiltinTransformers::decimal);
    registry.registerTransformer(BuiltinOperatorCode.STRING.name(), BuiltinTransformers::string);
    registry.registerTransformer(BuiltinOperatorCode.TRIM.name(), BuiltinTransformers::trim);
    registry.registerTransformer(BuiltinOperatorCode.MAP.name(), BuiltinTransformers::map);
  }
  /** 转为精确数字，不修改上报快照。 */
  private static JsonNode decimal(JsonNode value, JsonNode spec) {
    try {
      return DecimalNode.valueOf(new BigDecimal(value.asText()));
    } catch (NumberFormatException e) {
      throw new MissingRuleInputException("INVALID_DECIMAL");
    }
  }
  /** 标量转为字符串，不修改上报快照。 */
  private static JsonNode string(JsonNode value, JsonNode spec) {
    if (value.isContainerNode()) throw new MissingRuleInputException("SCALAR_REQUIRED");
    return TextNode.valueOf(value.asText());
  }
  /** 移除字符串首尾空格，不修改上报快照。 */
  private static JsonNode trim(JsonNode value, JsonNode spec) {
    if (!value.isTextual()) throw new MissingRuleInputException("STRING_REQUIRED");
    return TextNode.valueOf(value.asText().trim());
  }
  /** 按固定字典转换枚举值，不修改上报快照。 */
  private static JsonNode map(JsonNode value, JsonNode spec) {
    JsonNode mapped = spec.path("mapping").get(value.asText());
    if (mapped == null) throw new MissingRuleInputException("UNMAPPED_VALUE");
    return mapped;
  }
}
