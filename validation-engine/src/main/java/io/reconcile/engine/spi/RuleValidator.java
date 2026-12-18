package io.reconcile.engine.spi;

import io.reconcile.api.model.Models.CheckResult;
import io.reconcile.engine.model.ValidationContext;

/**
 * 平台内部原子规则及历史远程执行器复用的执行契约，不属于业务采集 SDK。 普通业务方只上报输入、实际结果和依据快照；规则由平台配置并执行。 新增平台 Java 扩展使用
 * RuleExecutor，在服务端部署，不能要求业务应用注册本接口的 Bean。
 */
@FunctionalInterface
public interface RuleValidator {
  /** 执行单条业务/原子校验并返回标准结果，不能修改真实业务数据。 */
  CheckResult validate(ValidationContext context) throws Exception;
}
