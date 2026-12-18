package io.reconcile.rocketmq;

import static org.junit.Assert.*;

import io.reconcile.api.model.Models.*;
import io.reconcile.api.security.Signatures;
import io.reconcile.api.support.Json;
import io.reconcile.rocketmq.consumer.RocketMqBatchListener;
import io.reconcile.rocketmq.context.RocketMqContextAdapter;
import io.reconcile.rocketmq.producer.RocketMqSender;
import io.reconcile.rocketmq.server.schedule.DefaultRocketMqScheduledMessageSender;
import io.reconcile.rocketmq.server.transport.RocketMqReportTransport;
import io.reconcile.rocketmq.server.transport.RocketMqTaskDispatcher;
import io.reconcile.sdk.context.ContextCarrier;
import io.reconcile.sdk.context.ContextPropagation;
import io.reconcile.sdk.context.ContextTransportAdapter;
import io.reconcile.sdk.context.CorrelationScope;
import io.reconcile.sdk.context.PropagationOptions;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.apache.rocketmq.client.consumer.listener.*;
import org.apache.rocketmq.client.producer.*;
import org.apache.rocketmq.common.message.*;
import org.junit.Test;

/** 使用 Apache 消息与客户端类型验证协议、发送状态、定时语义、上下文及消费重试。 */
public class RocketMqTransportTest {
  /** 测试生产者只截获发送，不建立网络连接。 */
  static class CapturingProducer extends DefaultMQProducer {
    /** 最后提交的真实 Apache 消息。 */
    Message message;
    /** 可注入的 Broker 返回状态。 */
    SendStatus status = SendStatus.SEND_OK;
    /** 最后使用的发送预算。 */
    long timeout;
    /** 模拟确认状态，调用真实签名和消息构造逻辑。 */
    @Override
    public SendResult send(Message message, long timeout) {
      this.message = message;
      this.timeout = timeout;
      SendResult result = new SendResult();
      result.setSendStatus(status);
      return result;
    }
  }
  /** 分发任务的消息正文有签名，keys 与 taskId 一致。 */
  @Test
  public void actualMessageCarriesSignedTaskAndId() throws Exception {
    CapturingProducer p = new CapturingProducer();
    ValidationTask t = new ValidationTask();
    t.taskId = "task-1";
    t.executor = new ExecutorSpec();
    t.executor.endpoint = "validation-task";
    new RocketMqTaskDispatcher(new RocketMqSender(p, "platform", "platform-signing-key"))
        .dispatch(t);
    assertEquals("validation-task", p.message.getTopic());
    assertEquals("task-1", p.message.getKeys());
    SignedMessage e =
        Json.read(new String(p.message.getBody(), StandardCharsets.UTF_8), SignedMessage.class);
    assertTrue(Signatures.verify(e, "platform-signing-key"));
    assertEquals("task-1", Json.read(e.body, ValidationTask.class).taskId);
    assertEquals(3000, p.timeout);
  }
  /** 收到 SEND_OK 才返回 BROKER_ACCEPTED，其他确认状态不能伪装成功。 */
  @Test
  public void reportAckRequiresSendOk() throws Exception {
    CapturingProducer p = new CapturingProducer();
    ValidationReport r = new ValidationReport();
    r.taskId = "task-2";
    RocketMqReportTransport transport =
        new RocketMqReportTransport(
            new RocketMqSender(p, "app", "application-signing-key"), "reports");
    assertEquals("BROKER_ACCEPTED", transport.send(r).status);
    for (SendStatus status : SendStatus.values()) {
      if (status == SendStatus.SEND_OK) continue;
      p.status = status;
      try {
        transport.send(r);
        fail("Unconfirmed send accepted");
      } catch (IllegalStateException expected) {
        assertTrue(expected.getMessage().contains(status.name()));
      }
    }
    try {
      RocketMqSender.requireAccepted(null);
      fail();
    } catch (IllegalStateException expected) {
    }
  }
  /** 定时发送使用绝对时间；超出配置上限时失败，不悄悄改成立即发送。 */
  @Test
  public void timerUsesAbsoluteTimestampAndBoundsDelay() throws Exception {
    CapturingProducer p = new CapturingProducer();
    DefaultRocketMqScheduledMessageSender sender =
        new DefaultRocketMqScheduledMessageSender(p, 2500, 10000, () -> 1000);
    Message normal = new Message("normal", new byte[0]);
    sender.send(normal, 0);
    assertEquals(0, normal.getDeliverTimeMs());
    Message future = new Message("timer", new byte[0]);
    sender.send(future, 8000);
    assertEquals(8000, future.getDeliverTimeMs());
    Message past = new Message("timer", new byte[0]);
    sender.send(past, 900);
    assertEquals(900, past.getDeliverTimeMs());
    try {
      sender.send(new Message("timer", new byte[0]), 20000);
      fail();
    } catch (IllegalArgumentException expected) {
    }
    assertEquals(2500, p.timeout);
  }
  /** 处理异常必须让实际 RocketMQ 回调返回重试；成功才确认。 */
  @Test
  public void consumerAckTracksProcessingOutcome() {
    RocketMqBatchListener bad =
        new RocketMqBatchListener() {
          public void onMessage(List<? extends Message> messages) throws Exception {
            throw new IllegalStateException("store unavailable");
          }
        };
    assertEquals(
        ConsumeConcurrentlyStatus.RECONSUME_LATER,
        bad.consumeMessage(Collections.<MessageExt>emptyList(), null));
    assertEquals(1, bad.failedBatches.get());
    RocketMqBatchListener good =
        new RocketMqBatchListener() {
          public void onMessage(List<? extends Message> messages) {}
        };
    assertEquals(
        ConsumeConcurrentlyStatus.CONSUME_SUCCESS,
        good.consumeMessage(Collections.<MessageExt>emptyList(), null));
  }
  /** 上下文属性与业务消息属性隔离，重复消费复用原键。 */
  @Test
  public void contextTravelsInMessageProperties() {
    PropagationOptions options = new PropagationOptions();
    PropagationOptions.Channel c = new PropagationOptions.Channel();
    c.mode = PropagationOptions.Mode.MIDDLEWARE;
    c.adapterId = "rocketmq-context";
    c.scenes.add("LIMIT_CHECK");
    options.channels.put("limit-message", c);
    ContextPropagation propagation =
        new ContextPropagation(
            options,
            Collections.<ContextTransportAdapter>singletonList(new RocketMqContextAdapter()));
    Message message = new Message("business", new byte[0]);
    message.putUserProperty("business", "keep");
    String key;
    try (CorrelationScope scope = CorrelationScope.open("LIMIT_CHECK")) {
      key = CorrelationScope.current().reconcileKey;
      assertTrue(propagation.inject("limit-message", message));
    }
    for (int i = 0; i < 2; i++)
      try (CorrelationScope scope = propagation.restore("limit-message", message)) {
        assertEquals(key, CorrelationScope.current().reconcileKey);
      }
    assertNull(CorrelationScope.current());
    assertEquals("keep", message.getUserProperty("business"));
    assertFalse(propagation.inject("limit-message", message));
    assertNull(message.getUserProperty(ContextCarrier.KEY));
  }
}
