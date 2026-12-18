package io.reconcile.rocketmq.producer;

import io.reconcile.api.security.Signatures;
import io.reconcile.api.support.Json;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import org.apache.rocketmq.client.producer.*;
import org.apache.rocketmq.common.message.Message;

/** RocketMQ 发送封装：签名绑定生产者身份和正文，只有 SEND_OK 才报告 Broker 接收。 */
public final class RocketMqSender {
  /** 外部管理生命周期的 Apache RocketMQ 生产者。 */
  private final MQProducer producer;
  /** 平台授权的应用或执行器身份，不从消息正文推断。 */
  private final String principal;
  /** HMAC 签名密钥，不写入消息、日志或公开配置。 */
  private final String secret;
  /** 单次发送等待 Broker 确认的毫秒预算。 */
  private final long timeoutMs;
  /** 使用三秒发送预算，生产者需提前启动并配置 NameServer。 */
  public RocketMqSender(MQProducer producer, String principal, String secret) {
    this(producer, principal, secret, 3000);
  }
  /** 注入可配置发送预算；SDK 重试和备用 HTTP 保持同一事件编号。 */
  public RocketMqSender(MQProducer producer, String principal, String secret, long timeoutMs) {
    this.producer = Objects.requireNonNull(producer, "producer");
    Json.id(principal);
    Json.require(secret != null && secret.length() >= 16, "RocketMQ signing key required");
    Json.require(timeoutMs > 0 && timeoutMs <= 60000, "send timeout must be 1..60000ms");
    this.principal = principal;
    this.secret = secret;
    this.timeoutMs = timeoutMs;
  }
  /** 签名后同步等待 Broker 确认，异常向 SDK 传播以触发有限重试或 HTTP 降级。 */
  public void send(String topic, String eventId, Object body) throws Exception {
    Message message = message(topic, eventId, Signatures.sign(principal, secret, body));
    requireAccepted(producer.send(message, timeoutMs));
  }
  /** 构造真实 RocketMQ 消息；keys 用于检索，平台幂等仍依据已签名正文的事件编号。 */
  public static Message message(String topic, String eventId, Object envelope) {
    Json.require(topic != null && !topic.trim().isEmpty(), "topic required");
    Json.require(eventId != null && !eventId.trim().isEmpty(), "eventId required");
    Message message = new Message(topic, Json.write(envelope).getBytes(StandardCharsets.UTF_8));
    message.setKeys(eventId);
    message.setWaitStoreMsgOK(true);
    return message;
  }
  /** 拒绝空结果和刷盘/副本超时状态；这些状态可能已经写入，重试必须复用事件编号。 */
  public static void requireAccepted(SendResult result) {
    if (result == null || result.getSendStatus() != SendStatus.SEND_OK)
      throw new IllegalStateException(
          "RocketMQ send not confirmed: " + (result == null ? "null" : result.getSendStatus()));
  }
}
