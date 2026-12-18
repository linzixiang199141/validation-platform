package example.onboarding;

import io.reconcile.api.http.HttpJsonClient;
import io.reconcile.api.transport.EvidenceTransport;
import io.reconcile.rocketmq.producer.RocketMqSender;
import io.reconcile.rocketmq.transport.RocketMqEvidenceTransport;
import io.reconcile.sdk.capture.DeliveryMetrics;
import io.reconcile.sdk.transport.FallbackEvidenceTransport;
import io.reconcile.sdk.transport.HttpEvidenceTransport;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 可选消息通道：替换 HTTP 配置类，复用 SDK 装配提供的投递指标。 */
@Configuration
public class RocketMqCollectionConfiguration {
  /** 生命周期由 Spring 管理；不同应用使用平台分配的生产组和 Topic。 */
  @Bean(initMethod = "start", destroyMethod = "shutdown")
  public DefaultMQProducer evidenceProducer(
      @Value("${ROCKETMQ_PRODUCER_GROUP}") String group,
      @Value("${ROCKETMQ_NAMESRV_ADDR}") String namesrv) {
    DefaultMQProducer producer = new DefaultMQProducer(group);
    producer.setNamesrvAddr(namesrv);
    producer.setSendMsgTimeout(1000);
    return producer;
  }
  /** 消息身份与 HTTP 令牌身份保持一致，降级和重试保留原事件编号。 */
  @Bean
  public EvidenceTransport evidenceTransport(
      DefaultMQProducer producer, DeliveryMetrics metrics,
      @Value("${RECONCILE_PRINCIPAL}") String principal,
      @Value("${RECONCILE_MESSAGE_SECRET}") String secret,
      @Value("${RECONCILE_EVIDENCE_TOPIC}") String topic,
      @Value("${RECONCILE_PLATFORM_URL}") String baseUrl,
      @Value("${RECONCILE_APP_TOKEN}") String token) {
    EvidenceTransport primary = new RocketMqEvidenceTransport(
        new RocketMqSender(producer, principal, secret, 1000), topic);
    EvidenceTransport fallback = new HttpEvidenceTransport(
        new HttpJsonClient(baseUrl, token, 1000), "/evidence");
    return new FallbackEvidenceTransport(primary, fallback, 10000, metrics);
  }
}
