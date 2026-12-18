package io.reconcile.engine.operator;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;

/** 内置与平台扩展共享的严格类型工具，不隐式将缺字段或字符串转换成零。 */
public final class RuleValues {
  /** 工具类不创建实例。 */
  private RuleValues() {}
  /** 读取精确数字；类型不正确时返回无法比较语义。 */
  public static BigDecimal number(JsonNode value) {
    if (value == null || !value.isNumber()) throw new MissingRuleInputException("NUMBER_REQUIRED");
    return value.decimalValue();
  }
  /** 数字按数学值比较，其他值保持 JSON 类型和数组顺序语义。 */
  public static boolean equal(JsonNode a, JsonNode b) {
    if (a.isNumber() && b.isNumber()) return number(a).compareTo(number(b)) == 0;
    if (a.getNodeType() != b.getNodeType()) throw new MissingRuleInputException("TYPE_MISMATCH");
    return a.equals(b);
  }
  /** 读取布尔值，不将文本或数字自动解释为真假。 */
  public static boolean bool(JsonNode value) {
    if (!value.isBoolean()) throw new MissingRuleInputException("BOOLEAN_REQUIRED");
    return value.booleanValue();
  }
}
