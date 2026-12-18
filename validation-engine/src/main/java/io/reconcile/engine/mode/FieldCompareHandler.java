package io.reconcile.engine.mode;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import io.reconcile.api.model.Models.*;
import io.reconcile.engine.RuleEvaluation;

/** 字段模式：独立取左右值，支持不同路径与字段转换。 */
public final class FieldCompareHandler implements RuleModeHandler {
  /** 编排本模式所需步骤，算子按平台目录解析。 */
  @Override
  public CheckResult execute(
      ValidationTask task, CheckSpec rule, JsonNode root, RuleEvaluation evaluation) {
    JsonNode p = rule.params;
    return evaluation.compare(
        rule.checkId,
        evaluation.resolve(p.path("left"), root),
        evaluation.resolve(p.path("right"), root),
        p);
  }
}
