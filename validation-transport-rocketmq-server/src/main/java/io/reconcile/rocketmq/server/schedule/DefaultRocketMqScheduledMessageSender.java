package io.reconcile.rocketmq.server.schedule;

import io.reconcile.api.support.Json;
import io.reconcile.rocketmq.producer.RocketMqSender;
import java.util.Objects;
import java.util.function.LongSupplier;
import org.apache.rocketmq.client.producer.MQProducer;
import org.apache.rocketmq.common.message.Message;

/** RocketMQ 5 定时消息实现；Broker 必须启用定时消息，延迟 Topic 按 DELAY 类型创建。 */
public final class DefaultRocketMqScheduledMessageSender implements RocketMqScheduledMessageSender {
  /** 已启动的生产者，生命周期由外部 Spring 配置管理。 */
  private final MQProducer producer;
  /** 发送确认预算，毫秒。 */
  private final long timeoutMs;
  /** 允许的最大未来时间跨度，必须不大于 Broker 的 timerMaxDelaySec 配置。 */
  private final long maxDelayMs;
  /** 可注入时钟用于提前、准时和过期行为验证。 */
  private final LongSupplier clock;
  /** 生产入口：单次确认三秒，最大延迟一天。 */
  public DefaultRocketMqScheduledMessageSender(MQProducer producer) {
    this(producer, 3000, 86400000L, System::currentTimeMillis);
  }
  /** 显式配置预算、Broker 延迟上限和时钟，不自动改变 Broker 配置。 */
  public DefaultRocketMqScheduledMessageSender(
      MQProducer producer, long timeoutMs, long maxDelayMs, LongSupplier clock) {
    this.producer = Objects.requireNonNull(producer, "producer");
    this.clock = Objects.requireNonNull(clock, "clock");
    Json.require(timeoutMs > 0 && timeoutMs <= 60000, "Invalid send timeout");
    Json.require(maxDelayMs > 0, "Invalid maximum delay");
    this.timeoutMs = timeoutMs;
    this.maxDelayMs = maxDelayMs;
  }
  /** 普通消息立即发送；定时消息设置绝对毫秒时间，拒绝超过 Broker 配置上限的计划。 */
  @Override
  public void send(Message message, long deliverAt) throws Exception {
    Json.require(deliverAt >= 0, "Invalid delivery time");
    if (deliverAt > 0) {
      long now = clock.getAsLong();
      Json.require(
          deliverAt <= now || deliverAt - now <= maxDelayMs,
          "Delay exceeds configured Broker maximum");
      // 过期消息保留过去时间戳，由定时消息主题立即投递，避免改变消息类型。
      message.setDeliverTimeMs(deliverAt);
    }
    message.setWaitStoreMsgOK(true);
    RocketMqSender.requireAccepted(producer.send(message, timeoutMs));
  }
}
