package io.reconcile.rocketmq.server.schedule;

import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.model.Models;
import io.reconcile.api.security.Signatures;
import io.reconcile.api.support.Json;
import io.reconcile.rocketmq.consumer.RocketMqBatchListener;
import io.reconcile.server.schedule.PlatformWorker;
import io.reconcile.server.schedule.ScheduledWork;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.LongSupplier;
import org.apache.rocketmq.common.message.Message;

/** 平台内部调度监听器，普通任务与延迟检查主题均可绑定；由部署侧注册到真实消费者。 */
public final class RocketMqScheduleListener extends RocketMqBatchListener {
  /** 复用平台规则执行及到期检查入口，构造本监听器时 Worker 必须已装配完成。 */
  private final PlatformWorker worker;
  /** 平台专用验签密钥，应与调度发送端一致。 */
  private final String secret;
  /** 毫秒时钟，测试可注入，生产使用系统时间。 */
  private final LongSupplier clock;

  /** 生产装配入口；不负责创建、启动或关闭 ROCKETMQ 客户端。 */
  public RocketMqScheduleListener(PlatformWorker worker, String secret) {
    this(worker, secret, System::currentTimeMillis);
  }

  /** 注入测试时钟，以验证提前到达和超时重投。 */
  public RocketMqScheduleListener(PlatformWorker worker, String secret, LongSupplier clock) {
    this.worker = Objects.requireNonNull(worker, "worker");
    Json.require(secret != null && secret.length() >= 16, "platform signing key required");
    this.secret = secret;
    this.clock = Objects.requireNonNull(clock, "clock");
  }

  /** 逐条验签并同步处理；异常向客户端传播以请求重投，重复消息由平台状态和报告去重。 */
  @Override
  public void onMessage(List<? extends Message> messages) throws Exception {
    for (Message message : messages) {
      Models.SignedMessage signed =
          Json.read(
              new String(message.getBody(), StandardCharsets.UTF_8), Models.SignedMessage.class);
      if (!"platform".equals(signed.principal) || !Signatures.verify(signed, secret))
        throw new ProtocolException(403, "Invalid scheduling signature");
      ScheduledWork work = Json.read(signed.body, ScheduledWork.class);
      if (!Objects.equals(work.eventId, message.getKeys()))
        throw new ProtocolException(422, "Scheduling eventId mismatch");
      worker.consumeScheduled(work, clock.getAsLong());
    }
  }
}
