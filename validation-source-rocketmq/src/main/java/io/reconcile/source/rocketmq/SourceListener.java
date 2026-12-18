package io.reconcile.source.rocketmq;

import io.reconcile.source.mapping.SourceProcessor;
import java.util.List;
import org.apache.rocketmq.client.consumer.listener.*;
import org.apache.rocketmq.common.message.MessageExt;

/** 独立源消费组监听器；批内任意记录失败则重投，已成功记录由平台 eventId 去重。 */
public final class SourceListener implements MessageListenerConcurrently {
  /** 精确源 Topic，防止误配置多个订阅后混用映射和平台身份。 */
  private final String topic;
  /** 可并发复用的配置映射和持久上报处理器。 */
  private final SourceProcessor processor;
  /** 注入固定订阅和处理器，不在业务消费线程中安装该监听器。 */
  public SourceListener(String topic, SourceProcessor processor) {
    if (topic == null || processor == null)
      throw new IllegalArgumentException("Topic and processor required");
    this.topic = topic;
    this.processor = processor;
  }
  /** 平台确认后才 ACK；空批次直接成功，异常和未知主题都不吞掉消息。 */
  @Override
  public ConsumeConcurrentlyStatus consumeMessage(
      List<MessageExt> messages, ConsumeConcurrentlyContext context) {
    for (MessageExt message : messages)
      if (!topic.equals(message.getTopic())
          || processor.process(message.getBody()) == SourceProcessor.Result.RETRY)
        return ConsumeConcurrentlyStatus.RECONSUME_LATER;
    return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
  }
}
