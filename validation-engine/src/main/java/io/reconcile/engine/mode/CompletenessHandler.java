package io.reconcile.engine.mode;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import io.reconcile.api.model.Models.*;
import io.reconcile.engine.RuleEvaluation;

/** 完整性模式：保留缺侧明细，到期 MISSING 状态仍由平台到期机制产生。 */
public final class CompletenessHandler implements RuleModeHandler {
  /** 编排本模式所需步骤，算子按平台目录解析。 */
  @Override
  public CheckResult execute(
      ValidationTask task, CheckSpec rule, JsonNode root, RuleEvaluation evaluation) {
    JsonNode p = rule.params;
    JsonNode sides = p.path("sides");
    if (!sides.isArray() || sides.size() == 0)
      throw new IllegalArgumentException("Expected sides required");
    ArrayNode missing = JsonNodeFactory.instance.arrayNode();
    for (JsonNode side : sides)
      if (!task.results.containsKey(side.asText())) missing.add(side.asText());
    return evaluation.result(
        rule.checkId, missing.size() == 0, missing, JsonNodeFactory.instance.arrayNode());
  }
}
