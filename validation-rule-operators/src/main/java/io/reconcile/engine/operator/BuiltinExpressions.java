package io.reconcile.engine.operator;

import static io.reconcile.engine.operator.RuleValues.*;

import com.fasterxml.jackson.databind.node.*;

/** 二元表达式默认目录；运算前两个子表达式均已求值，保留现有非短路语义。 */
final class BuiltinExpressions {
  /** 默认目录不创建实例。 */
  private BuiltinExpressions() {}
  /** 安装算术、关系与逻辑运算，精度由 BigDecimal 保证。 */
  static void register(RuleOperatorRegistry registry) {
    registry.registerExpression(
        BuiltinOperatorCode.ADD.name(), (a, b, p) -> DecimalNode.valueOf(number(a).add(number(b))));
    registry.registerExpression(
        BuiltinOperatorCode.SUBTRACT.name(),
        (a, b, p) -> DecimalNode.valueOf(number(a).subtract(number(b))));
    registry.registerExpression(
        BuiltinOperatorCode.MULTIPLY.name(),
        (a, b, p) -> DecimalNode.valueOf(number(a).multiply(number(b))));
    registry.registerExpression(
        BuiltinOperatorCode.EQUAL.name(), (a, b, p) -> BooleanNode.valueOf(equal(a, b)));
    registry.registerExpression(
        BuiltinOperatorCode.LTE.name(),
        (a, b, p) -> BooleanNode.valueOf(number(a).compareTo(number(b)) <= 0));
    registry.registerExpression(
        BuiltinOperatorCode.GTE.name(),
        (a, b, p) -> BooleanNode.valueOf(number(a).compareTo(number(b)) >= 0));
    registry.registerExpression(
        BuiltinOperatorCode.AND.name(), (a, b, p) -> BooleanNode.valueOf(bool(a) & bool(b)));
    registry.registerExpression(
        BuiltinOperatorCode.OR.name(), (a, b, p) -> BooleanNode.valueOf(bool(a) | bool(b)));
  }
}
