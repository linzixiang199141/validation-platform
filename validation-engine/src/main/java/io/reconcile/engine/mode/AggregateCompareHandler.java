package io.reconcile.engine.mode;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import io.reconcile.api.model.Models.*;
import io.reconcile.engine.RuleEvaluation;

/** 集合模式：分别聚合双方数组，再使用统一比较算子。 */
public final class AggregateCompareHandler implements RuleModeHandler {
  /** 编排本模式所需步骤，算子按平台目录解析。 */
  @Override
  public CheckResult execute(
      ValidationTask task, CheckSpec rule, JsonNode root, RuleEvaluation evaluation) {
    JsonNode p = rule.params;
    return evaluation.compare(
        rule.checkId,
        evaluation.aggregate(p.path("left"), root),
        evaluation.aggregate(p.path("right"), root),
        p);
  }
}
