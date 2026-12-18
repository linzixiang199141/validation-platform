package io.reconcile.engine;

import com.fasterxml.jackson.databind.*;
import io.reconcile.api.model.Models.*;
import io.reconcile.engine.operator.RuleOperatorRegistry;
import io.reconcile.engine.operator.ValueResolver;

/** 单次规则求值工具；负责取值和执行边界，具体运算委托平台注册的算子。 */
public final class RuleEvaluation {
  /** 启动阶段冻结的算子目录，不接受上报数据注册代码。 */
  private final RuleOperatorRegistry operators;
  /** 与平台协议无关的嵌套取值解释器。 */
  private final ValueResolver values;
  /** 注入完整目录；执行器创建后算子语义保持稳定。 */
  public RuleEvaluation(RuleOperatorRegistry operators) {
    this.operators = operators.freeze();
    this.values = new ValueResolver(operators);
  }
  /** 解析当前操作数，递归深度从零开始。 */
  public JsonNode resolve(JsonNode spec, JsonNode root) {
    return values.resolve(spec, root);
  }
  /** 聚合操作数也由通用取值解释器执行，支持来源为嵌套筛选、投影和展开。 */
  public JsonNode aggregate(JsonNode spec, JsonNode root) {
    return values.resolve(spec, root);
  }
  /** 根据规则中的比较名称派发，保留左右实际值用于差异定位。 */
  public CheckResult compare(String id, JsonNode a, JsonNode b, JsonNode options) {
    boolean pass =
        operators.comparison(options.path("operator").asText("EQUAL")).compare(a, b, options);
    return result(id, pass, a, b);
  }
  /** 将模式处理器输出统一为平台规则结果。 */
  public CheckResult result(String id, boolean pass, JsonNode actual, JsonNode expected) {
    CheckResult result =
        CheckResult.of(
            id,
            pass ? CheckStatus.PASS : CheckStatus.FAIL,
            pass ? "RULE_PASSED" : "RULE_DIFFERENCE");
    result.actual = actual;
    result.expected = expected;
    return result;
  }
}
