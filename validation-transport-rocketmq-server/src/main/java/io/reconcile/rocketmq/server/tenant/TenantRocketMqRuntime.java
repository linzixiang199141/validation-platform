package io.reconcile.rocketmq.server.tenant;

import io.reconcile.engine.operator.RuleOperatorRegistry;
import io.reconcile.engine.spi.RuleExecutor;
import io.reconcile.rocketmq.server.config.RocketMqServerOptions;
import io.reconcile.rocketmq.server.schedule.*;
import io.reconcile.server.schedule.PlatformWorker;
import io.reconcile.server.tenant.*;
import java.util.*;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.common.consumer.ConsumeFromWhere;

/** 租户独立生产者、证据/调度消费者、Worker；启动中途失败回收已启动资源。 */
public final class TenantRocketMqRuntime implements AutoCloseable {
  /** 自有客户端资源，逆序释放。 */
  private final List<AutoCloseable> owned = new ArrayList<>();
  /** 资源管理器，后台与数据库始终绑定同一租户。 */
  private final TenantResources resources;
  /** 创建后即启动，Spring 仅在显式多租户 MQ 模式创建此 Bean。 */
  public TenantRocketMqRuntime(
      TenantProperties tenants,
      TenantRocketMqProperties mq,
      TenantRegistry registry,
      TenantResources resources,
      RuleOperatorRegistry operators,
      Map<String, RuleExecutor> extensions)
      throws Exception {
    this.resources = resources;
    validate(tenants, mq, registry);
    try {
      for (Map.Entry<String, RocketMqServerOptions> entry : mq.getTenants().entrySet()) {
        String tenant = entry.getKey();
        RocketMqServerOptions o = entry.getValue();
        DefaultMQProducer producer = new DefaultMQProducer(o.getProducerGroup());
        producer.setNamesrvAddr(o.getNamesrvAddr());
        producer.setSendMsgTimeout(o.getSendTimeoutMs());
        producer.setInstanceName("reconcile-" + tenant);
        owned.add(producer::shutdown);
        producer.start();
        RocketMqScheduleTransport transport =
            new RocketMqScheduleTransport(
                new DefaultRocketMqScheduledMessageSender(
                    producer, o.getSendTimeoutMs(), o.getMaxDelayMs(), System::currentTimeMillis),
                o.getDispatchTopic(),
                o.getDeadlineTopic(),
                o.getPlatformSecret());
        PlatformWorker worker =
            resources.configureWorker(
                tenant, tenants.getTenants().get(tenant).getWorkerThreads(), operators, transport);
        extensions.forEach(worker::registerRule);
        owned.add(worker);
        worker.start();
        consume(
            tenant,
            o.getEvidenceGroup(),
            o,
            new TenantEvidenceListener(
                tenant, o.getEvidenceTopic(), o.getProducerSecrets(), registry, resources),
            o.getEvidenceTopic());
        consume(
            tenant,
            o.getScheduleGroup(),
            o,
            new RocketMqScheduleListener(worker, o.getPlatformSecret()),
            o.getDispatchTopic(),
            o.getDeadlineTopic());
      }
    } catch (Exception e) {
      close();
      throw e;
    }
  }
  /** 启动前检查完整资源映射；不同租户不得共用消息 Topic、消费组或内部签名。 */
  public static void validate(
      TenantProperties tenants, TenantRocketMqProperties mq, TenantRegistry registry) {
    if (!tenants.getTenants().keySet().equals(mq.getTenants().keySet()))
      throw new IllegalArgumentException("Every tenant needs exact MQ mapping");
    Set<String> topics = new HashSet<>(), groups = new HashSet<>(), keys = new HashSet<>();
    mq.getTenants()
        .forEach(
            (tenant, o) -> {
              o.validate();
              for (String t :
                  Arrays.asList(o.getEvidenceTopic(), o.getDispatchTopic(), o.getDeadlineTopic()))
                if (!topics.add(t))
                  throw new IllegalArgumentException("Distinct tenant Topics required");
              for (String g :
                  Arrays.asList(o.getProducerGroup(), o.getEvidenceGroup(), o.getScheduleGroup()))
                if (!groups.add(g))
                  throw new IllegalArgumentException("Distinct tenant groups required");
              if (!keys.add(o.getPlatformSecret()))
                throw new IllegalArgumentException(
                    "Distinct internal tenant signing keys required");
              o.getProducerSecrets()
                  .forEach(
                      (principal, secret) -> {
                        registry.verify(registry.resolve(principal), tenant);
                        if (secret == null || secret.length() < 16)
                          throw new IllegalArgumentException("Producer signing key required");
                      });
            });
  }
  /** 消费者线程数、重试次数及 Topic 订阅均固定在租户资源范围。 */
  private void consume(
      String tenant,
      String group,
      RocketMqServerOptions o,
      MessageListenerConcurrently listener,
      String... topics)
      throws Exception {
    DefaultMQPushConsumer consumer = new DefaultMQPushConsumer(group);
    owned.add(consumer::shutdown);
    consumer.setInstanceName("reconcile-" + tenant);
    consumer.setNamesrvAddr(o.getNamesrvAddr());
    consumer.setConsumeFromWhere(ConsumeFromWhere.CONSUME_FROM_FIRST_OFFSET);
    consumer.setConsumeThreadMin(o.getConsumeThreadMin());
    consumer.setConsumeThreadMax(o.getConsumeThreadMax());
    consumer.setConsumeMessageBatchMaxSize(1);
    consumer.setMaxReconsumeTimes(o.getMaxReconsumeTimes());
    consumer.registerMessageListener(listener);
    for (String topic : topics) consumer.subscribe(topic, "*");
    consumer.start();
  }
  /** 先停消费再停 Worker 和发送端，容器随后释放数据库。 */
  public void close() {
    for (int i = owned.size() - 1; i >= 0; i--) {
      try {
        owned.get(i).close();
      } catch (Exception ignored) {
      }
    }
    owned.clear();
  }
}
