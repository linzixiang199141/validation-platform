package io.reconcile.engine.executor;

import io.reconcile.api.model.Models.*;
import io.reconcile.api.support.Json;
import io.reconcile.engine.RuleEvaluation;
import io.reconcile.engine.mode.AggregateCompareHandler;
import io.reconcile.engine.mode.AssertionHandler;
import io.reconcile.engine.mode.CompletenessHandler;
import io.reconcile.engine.mode.FieldCompareHandler;
import io.reconcile.engine.mode.RuleModeHandler;
import io.reconcile.engine.model.ValidationContext;
import io.reconcile.engine.operator.MissingRuleInputException;
import io.reconcile.engine.operator.RuleOperatorRegistry;
import io.reconcile.engine.spi.RuleExecutor;
import java.util.*;

/** 声明式规则入口：按模式查表派发，求值、转换、比较和聚合均委托独立处理器。 */
public final class ConfiguredRuleExecutor implements RuleExecutor {
  /** 旧 ruleType 配置兼容入口；同样通过原子规则处理器表派发。 */
  private final BuiltinRules legacy = new BuiltinRules();
  /** 固定的规则模式处理器，每个模式有独立实现类。 */
  private final Map<RuleMode, RuleModeHandler> handlers;
  /** 共享只读算子目录的单次求值编排器。 */
  private final RuleEvaluation evaluation;
  /** 仅使用默认算子，适合独立测试或无扩展部署。 */
  public ConfiguredRuleExecutor() {
    this(new RuleOperatorRegistry());
  }
  /** 使用平台启动时注册的内置和扩展算子，并立即冻结注册表。 */
  public ConfiguredRuleExecutor(RuleOperatorRegistry operators) {
    evaluation = new RuleEvaluation(operators);
    Map<RuleMode, RuleModeHandler> modes = new EnumMap<>(RuleMode.class);
    modes.put(RuleMode.FIELD_COMPARE, new FieldCompareHandler());
    modes.put(RuleMode.ASSERTION, new AssertionHandler());
    modes.put(RuleMode.AGGREGATE_COMPARE, new AggregateCompareHandler());
    modes.put(RuleMode.COMPLETENESS, new CompletenessHandler());
    handlers = Collections.unmodifiableMap(modes);
  }
  /** 依据缺失统一输出无法比较；配置错误由外层 RuleEngine 统一转为 ERROR。 */
  @Override
  public CheckResult execute(ValidationTask task, CheckSpec rule) {
    if (rule.mode == null) return legacy.validate(new ValidationContext(task, rule, null));
    RuleModeHandler handler = handlers.get(rule.mode);
    if (handler == null) throw new IllegalArgumentException("Unsupported rule mode");
    try {
      return handler.execute(task, rule, Json.tree(task), evaluation);
    } catch (MissingRuleInputException e) {
      return CheckResult.of(rule.checkId, CheckStatus.UNCOMPARABLE, e.getMessage());
    }
  }
}
