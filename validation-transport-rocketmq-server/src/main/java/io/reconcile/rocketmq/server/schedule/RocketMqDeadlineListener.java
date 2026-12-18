package io.reconcile.rocketmq.server.schedule;

import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.model.Models;
import io.reconcile.api.security.Signatures;
import io.reconcile.api.support.Json;
import io.reconcile.rocketmq.consumer.RocketMqBatchListener;
import io.reconcile.server.service.ValidationService;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.apache.rocketmq.common.message.Message;

/** 平台到期事件监听器。验签后按实例/任务键检查；本类不实现 Broker 延迟发送能力。 */
public final class RocketMqDeadlineListener extends RocketMqBatchListener {
  /** 到期检查消息，携带实例或任务标识与应检查时刻。 */
  public static class Deadline {
    /** 平台生成的实例键，隔离应用、场景、计划、批次、阶段和业务关联键。 */
    public String caseId;
    /** 平台生成的校验任务键，关联固定规则和输入摘要，重试保持不变。 */
    public String taskId;

    /** 到期检查目标时刻，Unix 毫秒；消息提前到达不能判定缺失。 */
    public long checkAt;
  }

  /** 平台或远程执行服务实例，通过容器注入，统一处理权限和状态变更。 */
  private final ValidationService service;
  /** 验证平台下发任务/到期消息的签名密钥，不输出到日志。 */
  private final String platformSecret;

  /** 构造RocketMqDeadlineListener，固定所需依赖和运行参数；平台到期事件监听器。验签后按实例/任务键检查；本类不实现 Broker 延迟发送能力。 */
  public RocketMqDeadlineListener(ValidationService service, String platformSecret) {
    this.service = service;
    this.platformSecret = platformSecret;
  }

  /** 逐条处理消息，先验证签名和权限，处理失败抛出异常以请求 Broker 重投。 */
  public void onMessage(List<? extends Message> messages) throws Exception {
    for (Message m : messages) {
      Models.SignedMessage signed =
          Json.read(new String(m.getBody(), StandardCharsets.UTF_8), Models.SignedMessage.class);
      if (!"platform".equals(signed.principal) || !Signatures.verify(signed, platformSecret))
        throw new ProtocolException(403, "Invalid deadline signature");
      Deadline d = Json.read(signed.body, Deadline.class);
      long now = System.currentTimeMillis();
      if (now < d.checkAt) throw new IllegalStateException("Deadline message arrived early");
      if (d.taskId != null) service.expireTask(d.taskId, now);
      else service.expireCase(d.caseId, now);
    }
  }
}
