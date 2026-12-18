package io.reconcile.engine.mode;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import io.reconcile.api.model.Models.*;
import io.reconcile.engine.RuleEvaluation;

/** 断言模式：处理适用条件和布尔表达式，条件不满足输出 SKIP。 */
public final class AssertionHandler implements RuleModeHandler {
  /** 编排本模式所需步骤，算子按平台目录解析。 */
  @Override
  public CheckResult execute(
      ValidationTask task, CheckSpec rule, JsonNode root, RuleEvaluation evaluation) {
    JsonNode p = rule.params;
    if (p.has("when")) {
      JsonNode gate = evaluation.resolve(p.get("when"), root);
      if (!gate.isBoolean()) throw new IllegalArgumentException("Boolean when required");
      if (!gate.booleanValue())
        return CheckResult.of(rule.checkId, CheckStatus.SKIP, "CONDITION_NOT_APPLICABLE");
    }
    JsonNode value = evaluation.resolve(p.path("assertion"), root);
    if (!value.isBoolean()) throw new IllegalArgumentException("Boolean assertion required");
    return evaluation.result(rule.checkId, value.booleanValue(), value, BooleanNode.TRUE);
  }
}
