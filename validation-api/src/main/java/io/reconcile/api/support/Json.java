package io.reconcile.api.support;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** 严格 JSON 工具与规范化摘要计算。字段排序后计算 SHA-256，保证 Map 顺序不影响幂等。 */
public final class Json {
  /** 内部共享严格 JSON 编解码器，拒绝重复键和尾随内容，不对外暴露可变配置。 */
  private static final ObjectMapper MAPPER =
      new ObjectMapper()
          .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

  /** 构造Json，固定所需依赖和运行参数；严格 JSON 工具与规范化摘要计算。字段排序后计算 SHA-256，保证 Map 顺序不影响幂等。 */
  private Json() {}

  /** 将对象严格序列化为 JSON，失败明确抛出异常，不返回空串冒充成功。 */
  public static String write(Object value) {
    try {
      return MAPPER.writeValueAsString(value);
    } catch (Exception e) {
      throw new IllegalArgumentException("JSON encode failed", e);
    }
  }

  /** 解析严格 JSON 或读取缓存请求体；无效内容拒绝，避免类型/尾随内容歧义。 */
  public static <T> T read(String text, Class<T> type) {
    try {
      return MAPPER.readValue(text, type);
    } catch (Exception e) {
      throw new IllegalArgumentException("Invalid JSON", e);
    }
  }

  /** 将对象转换为独立 JSON 树用于快照和规则取值。 */
  public static JsonNode tree(Object value) {
    return MAPPER.valueToTree(value);
  }

  /** 通过严格 JSON 创建协议对象深副本，隔离调用方后续修改。 */
  public static <T> T copy(T value, Class<T> type) {
    return read(write(value), type);
  }

  /** 规范化字段顺序后计算 SHA-256 摘要，用于去重、任务绑定和关联键标准化。 */
  public static String digest(Object value) {
    try {
      byte[] bytes =
          MessageDigest.getInstance("SHA-256")
              .digest(write(sorted(tree(value))).getBytes(StandardCharsets.UTF_8));
      StringBuilder b = new StringBuilder();
      for (byte x : bytes) b.append(String.format("%02x", x & 255));
      return b.toString();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  /** 递归规范化对象字段顺序，数组保留业务顺序。 */
  private static JsonNode sorted(JsonNode n) {
    if (n.isObject()) {
      ObjectNode o = JsonNodeFactory.instance.objectNode();
      List<String> keys = new ArrayList<>();
      n.fieldNames().forEachRemaining(keys::add);
      Collections.sort(keys);
      for (String k : keys) o.set(k, sorted(n.get(k)));
      return o;
    }
    if (n.isArray()) {
      ArrayNode a = JsonNodeFactory.instance.arrayNode();
      n.forEach(x -> a.add(sorted(x)));
      return a;
    }
    return n;
  }

  /** 检查协议前置条件，失败抛出明确参数异常而非继续处理不完整数据。 */
  public static void require(boolean condition, String message) {
    if (!condition) throw new IllegalArgumentException(message);
  }

  /** 限制标识长度和字符集，避免异常键进入持久层和协议路由。 */
  public static void id(String value) {
    require(value != null && value.matches("[A-Za-z0-9_.:-]{1,128}"), "Invalid identifier");
  }
}
