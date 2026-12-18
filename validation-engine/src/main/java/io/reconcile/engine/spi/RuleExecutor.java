package io.reconcile.engine.spi;

import io.reconcile.api.model.Models.*;

/** 平台规则执行扩展接口；普通采集 SDK 不依赖此包。实现必须只读且接受固定输入快照。 */
public interface RuleExecutor {
  /** 执行一条规则并返回完整结果；不能写平台实例最终状态。 */
  CheckResult execute(ValidationTask task, CheckSpec rule) throws Exception;
}
