package io.reconcile.rocketmq.server.transport;

import io.reconcile.api.model.Models.*;
import io.reconcile.rocketmq.producer.RocketMqSender;
import io.reconcile.server.schedule.TaskDispatcher;

/** 可选远程校验任务 ROCKETMQ 分发器，使用任务标识作为幂等键。 */
public final class RocketMqTaskDispatcher implements TaskDispatcher {
  /** 带签名的 ROCKETMQ 发送封装，固定认证身份和密钥。 */
  private final RocketMqSender sender;

  /** 构造RocketMqTaskDispatcher，固定所需依赖和运行参数；可选远程校验任务 ROCKETMQ 分发器，使用任务标识作为幂等键。 */
  public RocketMqTaskDispatcher(RocketMqSender sender) {
    this.sender = sender;
  }

  /** 执行或发送一个固定任务；结果交回平台，禁止直接写实例最终状态。 */
  public void dispatch(ValidationTask task) throws Exception {
    sender.send(task.executor.endpoint, task.taskId, task);
  }
}
