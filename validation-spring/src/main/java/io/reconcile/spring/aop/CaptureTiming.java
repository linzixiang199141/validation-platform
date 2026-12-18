package io.reconcile.spring.aop;

/** 区分方法返回结果与已经提交的业务事实，避免将回滚数据作为真实结果。 */
public enum CaptureTiming {
  /** 方法返回后采集计算结果；不表示外层业务事务已经提交。 */
  RETURN,
  /** 当前 Spring 事务提交成功后上报，回滚和不存在事务时不产生成功证据。 */
  AFTER_COMMIT
}
