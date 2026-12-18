package io.reconcile.rocketmq.server.schedule;

import org.apache.rocketmq.common.message.Message;

/** ROCKETMQ 普通/延迟投递适配点，由平台部署侧桥接实际客户端 API，框架不猜测延迟 API。 */
@FunctionalInterface
public interface RocketMqScheduledMessageSender {
  /**
   * 发送已签名消息，deliverAt 为 Unix 毫秒；0 表示普通消息。 未来时刻须使用 Broker 延迟能力，已到期可立即投递；不得把过期 TTL 当延迟时间。 等待 Broker
   * 确认后返回，设置有限超时，失败抛异常，禁止静默丢弃。
   */
  void send(Message message, long deliverAt) throws Exception;
}
