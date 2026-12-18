package io.reconcile.rocketmq.transport;

import io.reconcile.api.model.Models.*;
import io.reconcile.api.transport.EvidenceTransport;
import io.reconcile.rocketmq.producer.RocketMqSender;

/** 采集事件 ROCKETMQ 通道。发送确认只表示 Broker 接收，平台另行消费持久化。 */
public final class RocketMqEvidenceTransport implements EvidenceTransport {
  /** 带签名的 ROCKETMQ 发送封装，固定认证身份和密钥。 */
  private final RocketMqSender sender;
  /** 部署配置指定的 Topic；可为不同接入方配置独立通道。 */
  private final String topic;

  /** 构造RocketMqEvidenceTransport，固定所需依赖和运行参数；采集事件 ROCKETMQ 通道。发送确认只表示 Broker 接收，平台另行消费持久化。 */
  public RocketMqEvidenceTransport(RocketMqSender sender, String topic) {
    this.sender = sender;
    this.topic = topic;
  }

  /** 发送固定协议对象并返回确认；网络失败抛出异常，重试不得更改事件/任务标识。 */
  public Receipt send(EvidenceEvent event) throws Exception {
    sender.send(topic, event.eventId, event);
    return new Receipt(event.eventId, "BROKER_ACCEPTED");
  }
}
