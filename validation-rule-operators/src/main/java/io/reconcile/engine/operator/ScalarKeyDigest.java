package io.reconcile.engine.operator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** 聚合明细的标量键摘要工具；保持原有键类型与序列化语义，不依赖对账平台的 Json 工具。 */
final class ScalarKeyDigest {
  /** 固定 JSON 编码器，仅编码单个标量，不暴露可变配置。 */
  private static final ObjectMapper MAPPER =
      new ObjectMapper()
          .enable(com.fasterxml.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

  /** 工具类不创建实例。 */
  private ScalarKeyDigest() {}

  /** 将带 JSON 类型的标量编码为稳定 SHA-256 键，字符串数字与数值数字不会混淆。 */
  static String digest(JsonNode scalar) {
    if (scalar == null || scalar.isMissingNode() || scalar.isNull() || scalar.isContainerNode())
      throw new MissingRuleInputException("MISSING_ITEM_KEY");
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256")
              .digest(
                  MAPPER
                      .writeValueAsString(MAPPER.valueToTree(scalar))
                      .getBytes(StandardCharsets.UTF_8));
      StringBuilder result = new StringBuilder();
      for (byte value : digest) result.append(String.format("%02x", value & 255));
      return result.toString();
    } catch (Exception e) {
      throw new IllegalStateException("Cannot encode aggregate key", e);
    }
  }
}
