package io.reconcile.engine.model;

import com.fasterxml.jackson.databind.JsonNode;
import io.reconcile.api.model.Models.*;

/** 可选远程原子校验上下文。包含任务、单规则和可追溯的补充证据。 */
public final class ValidationContext {
  /** 固定输入与规则的校验任务，不得直接修改后影响其他规则。 */
  public final ValidationTask task;
  /** 本次执行的单条规则配置，与 checkId 对应。 */
  public final CheckSpec check;
  /** 远程补充采集的校验证据，返回时附到结果以便追溯。 */
  public final JsonNode supplementalEvidence;

  /** 构造ValidationContext，固定所需依赖和运行参数；可选远程原子校验上下文。包含任务、单规则和可追溯的补充证据。 */
  public ValidationContext(ValidationTask task, CheckSpec check, JsonNode evidence) {
    this.task = task;
    this.check = check;
    this.supplementalEvidence = evidence;
  }
}
