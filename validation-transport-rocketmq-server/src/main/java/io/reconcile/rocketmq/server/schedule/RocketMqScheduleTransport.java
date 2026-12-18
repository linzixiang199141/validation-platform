package io.reconcile.rocketmq.server.schedule;

import io.reconcile.api.security.Signatures;
import io.reconcile.api.support.Json;
import io.reconcile.rocketmq.producer.RocketMqSender;
import io.reconcile.server.schedule.PlatformScheduleTransport;
import io.reconcile.server.schedule.ScheduledWork;
import java.util.Objects;
import org.apache.rocketmq.common.message.Message;

/** 平台内部调度的 ROCKETMQ 协议适配，与发给可选远程业务执行器的 RocketMqTaskDispatcher 分开。 */
public final class RocketMqScheduleTransport implements PlatformScheduleTransport {
  /** 部署侧提供的实际普通/延迟投递实现，并管理客户端生命周期。 */
  private final RocketMqScheduledMessageSender sender;
  /** 平台规则执行消息主题，可按部署配置隔离。 */
  private final String dispatchTopic;
  /** 平台到期检查消息主题，需要部署侧开通延迟消息能力。 */
  private final String deadlineTopic;
  /** 平台内部签名密钥，从私有配置注入，不写入日志。 */
  private final String secret;

  /** 显式注入主题、密钥和客户端桥接实现；不创建真实 ROCKETMQ 连接。 */
  public RocketMqScheduleTransport(
      RocketMqScheduledMessageSender sender,
      String dispatchTopic,
      String deadlineTopic,
      String secret) {
    this.sender = Objects.requireNonNull(sender, "sender");
    Json.require(
        dispatchTopic != null && !dispatchTopic.trim().isEmpty(), "dispatchTopic required");
    Json.require(
        deadlineTopic != null && !deadlineTopic.trim().isEmpty(), "deadlineTopic required");
    Json.require(secret != null && secret.length() >= 16, "platform signing key required");
    this.dispatchTopic = dispatchTopic;
    this.deadlineTopic = deadlineTopic;
    this.secret = secret;
  }

  /** 固定 platform 身份签名，保留稳定事件编号；执行用普通消息，到期检查用延迟消息。 */
  @Override
  public void publish(ScheduledWork work) throws Exception {
    work.validate();
    boolean dispatch = work.kind == ScheduledWork.Kind.DISPATCH;
    Message message =
        RocketMqSender.message(
            dispatch ? dispatchTopic : deadlineTopic,
            work.eventId,
            Signatures.sign("platform", secret, work));
    sender.send(message, dispatch ? 0 : work.executeAt);
  }
}
