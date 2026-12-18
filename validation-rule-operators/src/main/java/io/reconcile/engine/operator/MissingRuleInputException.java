package io.reconcile.engine.operator;
/** 缺少可信输入或类型不满足运算要求；平台将其映射为 UNCOMPARABLE，不能当成通过。 */
public final class MissingRuleInputException extends RuntimeException {
  /** 保存不含敏感原始数据的原因代码，供规则结果定位问题。 */
  public MissingRuleInputException(String reason) {
    super(reason);
  }
}
