package io.reconcile.engine;

import io.reconcile.api.model.Models.*;
import io.reconcile.api.support.Json;
import io.reconcile.engine.executor.ConfiguredRuleExecutor;
import io.reconcile.engine.script.LuaProcessExecutor;
import io.reconcile.engine.spi.RuleExecutor;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** 平台统一规则入口；内置、脚本、平台扩展共享结果协议，远程适配由调度层处理。 */
public final class RuleEngine {
  /** 平台发布的扩展实现，按 validatorId 注册；不接受使用方任意类名实例化。 */
  private final Map<String, RuleExecutor> extensions = new ConcurrentHashMap<>();
  /** 字段、断言、汇总与完整性配置执行器。 */
  private final ConfiguredRuleExecutor builtin;
  /** 平台隔离子进程中的 Lua 脚本执行器。 */
  private final LuaProcessExecutor script = new LuaProcessExecutor();
  /** 创建只含默认算子的规则引擎。 */
  public RuleEngine() {
    this(new io.reconcile.engine.operator.RuleOperatorRegistry());
  }
  /** 使用平台注册表创建规则引擎；构造时冻结算子目录。 */
  public RuleEngine(io.reconcile.engine.operator.RuleOperatorRegistry operators) {
    builtin = new ConfiguredRuleExecutor(operators);
  }
  /** 注册平台维护的完整规则实现，重复名称拒绝；部署启动时调用。 */
  public void register(String name, RuleExecutor executor) {
    Json.id(name);
    if (executor == null || extensions.putIfAbsent(name, executor) != null)
      throw new IllegalArgumentException("Duplicate/null extension");
  }
  /** 固定输入副本，识别业务执行异常，统一转换执行错误；校验不修改原数据。 */
  public CheckResult execute(ValidationTask input, CheckSpec spec) {
    ValidationTask task = Json.copy(input, ValidationTask.class);
    CheckSpec rule = Json.copy(spec, CheckSpec.class);
    try {
      if (task.deadlineAt <= System.currentTimeMillis())
        return CheckResult.of(rule.checkId, CheckStatus.ERROR, "RULE_DEADLINE_EXCEEDED");
      for (EvidenceEvent event : task.results.values())
        if (event.executionError != null)
          return CheckResult.of(rule.checkId, CheckStatus.ERROR, "BUSINESS_EXECUTION_ERROR");
      if (task.executor.type == ExecutorType.SCRIPT) return script.execute(task, rule);
      if (task.executor.type == ExecutorType.EXTENSION) {
        RuleExecutor e = extensions.get(rule.validatorId);
        if (e == null)
          return CheckResult.of(rule.checkId, CheckStatus.ERROR, "EXTENSION_NOT_REGISTERED");
        CheckResult r = e.execute(task, rule);
        if (r == null || r.status == null || !rule.checkId.equals(r.checkId))
          throw new IllegalArgumentException("Invalid extension result");
        return r;
      }
      return builtin.execute(task, rule);
    } catch (Exception e) {
      CheckResult r = CheckResult.of(rule.checkId, CheckStatus.ERROR, "RULE_EXECUTION_ERROR");
      r.message = e.getClass().getSimpleName();
      return r;
    }
  }
}
