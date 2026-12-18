package io.reconcile.engine.operator;

import static io.reconcile.engine.operator.RuleValues.*;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;

/** 默认比较算子目录；注册函数引用，执行阶段只按名称查表。 */
final class BuiltinComparisons {
  /** 默认目录不创建实例。 */
  private BuiltinComparisons() {}
  /** 安装保留名称；扩展必须使用新的名称，不能覆盖内置算子。 */
  static void register(RuleOperatorRegistry registry) {
    registry.registerComparison(BuiltinOperatorCode.EQUAL.name(), (a, b, p) -> equal(a, b));
    registry.registerComparison(BuiltinOperatorCode.NOT_EQUAL.name(), (a, b, p) -> !equal(a, b));
    registry.registerComparison(
        BuiltinOperatorCode.LTE.name(), (a, b, p) -> number(a).compareTo(number(b)) <= 0);
    registry.registerComparison(
        BuiltinOperatorCode.GTE.name(), (a, b, p) -> number(a).compareTo(number(b)) >= 0);
    registry.registerComparison(
        BuiltinOperatorCode.TOLERANCE.name(), BuiltinComparisons::tolerance);
  }
  /** 使用绝对差值与非负容差进行精确比较。 */
  private static boolean tolerance(JsonNode a, JsonNode b, JsonNode options) {
    BigDecimal tolerance = number(options.path("tolerance"));
    if (tolerance.signum() < 0) throw new IllegalArgumentException("Negative tolerance");
    return number(a).subtract(number(b)).abs().compareTo(tolerance) <= 0;
  }
}
