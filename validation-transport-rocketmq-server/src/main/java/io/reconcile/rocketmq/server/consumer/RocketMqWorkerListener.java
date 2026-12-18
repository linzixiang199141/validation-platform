package io.reconcile.rocketmq.server.consumer;

import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.security.Signatures;
import io.reconcile.api.support.Json;
import io.reconcile.rocketmq.consumer.RocketMqBatchListener;
import io.reconcile.worker.SceneValidationService;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.apache.rocketmq.common.message.Message;

/** 可选远程执行器任务监听器。验证平台签名和执行者归属后执行。 */
public final class RocketMqWorkerListener extends RocketMqBatchListener {
  /** 本任务选定的执行器或执行服务，负责校验但不能直接改最终实例状态。 */
  private final SceneValidationService executor;
  /** 验证平台下发任务/到期消息的签名密钥，不输出到日志。 */
  private final String platformSecret;
  /** 当前远程执行器被授权的主体，必须与任务声明匹配。 */
  private final String executorPrincipal;

  /** 构造RocketMqWorkerListener，固定所需依赖和运行参数；可选远程执行器任务监听器。验证平台签名和执行者归属后执行。 */
  public RocketMqWorkerListener(
      SceneValidationService executor, String platformSecret, String executorPrincipal) {
    this.executor = executor;
    this.platformSecret = platformSecret;
    this.executorPrincipal = executorPrincipal;
  }

  /** 逐条处理消息，先验证签名和权限，处理失败抛出异常以请求 Broker 重投。 */
  public void onMessage(List<? extends Message> messages) throws Exception {
    for (Message m : messages) {
      SignedMessage signed =
          Json.read(new String(m.getBody(), StandardCharsets.UTF_8), SignedMessage.class);
      if (!"platform".equals(signed.principal) || !Signatures.verify(signed, platformSecret))
        throw new ProtocolException(403, "Invalid task signature");
      ValidationTask task = Json.read(signed.body, ValidationTask.class);
      if (!executorPrincipal.equals(task.principal))
        throw new ProtocolException(403, "Wrong executor principal");
      executor.execute(task);
    }
  }
}
