package io.reconcile.engine.mode;

import com.fasterxml.jackson.databind.JsonNode;
import io.reconcile.api.model.Models.*;
import io.reconcile.engine.RuleEvaluation;

/** 单种规则语义的处理器；从声明式参数编排运算，不在处理器中硬编码业务场景。 */
public interface RuleModeHandler {
  /** 使用固定任务快照、规则参数和统一求值器产生一条结果。 */
  CheckResult execute(
      ValidationTask task, CheckSpec rule, JsonNode root, RuleEvaluation evaluation);
}
