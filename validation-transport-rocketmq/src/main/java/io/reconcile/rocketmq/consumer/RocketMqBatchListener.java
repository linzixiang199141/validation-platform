package io.reconcile.rocketmq.consumer;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.rocketmq.client.consumer.listener.*;
import org.apache.rocketmq.common.message.*;

/** RocketMQ 并发消费模板；全部处理成功才确认，失败交由 Broker 重试和死信策略处理。 */
public abstract class RocketMqBatchListener implements MessageListenerConcurrently {
  /** 失败批次数，不记录签名密钥或业务消息正文，可由监控系统读取。 */
  public final AtomicLong failedBatches = new AtomicLong();
  /** 实际 RocketMQ 消费回调，业务异常返回重试状态而不是误确认。 */
  @Override
  public final ConsumeConcurrentlyStatus consumeMessage(
      List<MessageExt> messages, ConsumeConcurrentlyContext context) {
    try {
      onMessage(messages);
      return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
    } catch (Exception failure) {
      if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
      failedBatches.incrementAndGet();
      return ConsumeConcurrentlyStatus.RECONSUME_LATER;
    }
  }
  /** 供协议测试与具体监听器复用；生产须注册本对象为 RocketMQ 消费监听器。 */
  public abstract void onMessage(List<? extends Message> messages) throws Exception;
}
