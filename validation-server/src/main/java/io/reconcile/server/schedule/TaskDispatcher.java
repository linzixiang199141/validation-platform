package io.reconcile.server.schedule;

import io.reconcile.api.model.Models.ValidationTask;

/** 平台任务发送/执行适配接口，调度器负责领取和重试，适配器负责单次处理。 */
@FunctionalInterface
public interface TaskDispatcher {
  /** 执行或发送一个固定任务；结果交回平台，禁止直接写实例最终状态。 */
  void dispatch(ValidationTask task) throws Exception;
}
