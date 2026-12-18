package io.reconcile.remotecompat;

import io.reconcile.api.model.Models.CheckResult;
import io.reconcile.engine.model.ValidationContext;
import io.reconcile.engine.spi.RuleValidator;
import io.reconcile.worker.spring.ValidationRule;

/** 远程限次规则示例 Bean，仅用于展示保留的扩展模式。 */
@ValidationRule(appId = "trade-source", sceneId = "LIMIT_CHECK", validatorId = "LIMIT_DECISION")
public class LimitDecisionValidator implements RuleValidator {
  /** 限次业务校验示例服务，只在可选远程执行器示例中使用。 */
  private final LimitAcceptanceService acceptance;

  /** 构造LimitDecisionValidator，固定所需依赖和运行参数；远程限次规则示例 Bean，仅用于展示保留的扩展模式。 */
  public LimitDecisionValidator(LimitAcceptanceService acceptance) {
    this.acceptance = acceptance;
  }

  /** 执行单条业务/原子校验并返回标准结果，不能修改真实业务数据。 */
  @Override
  public CheckResult validate(ValidationContext context) throws Exception {
    return acceptance.validate(context);
  }
}
