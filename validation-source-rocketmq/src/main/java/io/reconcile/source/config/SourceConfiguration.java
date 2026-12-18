package io.reconcile.source.config;

import io.reconcile.api.http.HttpJsonClient;
import io.reconcile.api.support.Json;
import io.reconcile.sdk.transport.HttpEvidenceTransport;
import io.reconcile.source.mapping.SourceProcessor;
import io.reconcile.source.rocketmq.SourceListener;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.common.consumer.ConsumeFromWhere;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;

/** 普通 Spring 配置，可由 XML/JavaConfig import，也可独立运行；不依赖 Spring Boot。 */
@Configuration
public class SourceConfiguration {
  /** 从只读本地配置文件加载源映射；平台凭据、NameServer 不放在业务消息里。 */
  @Bean
  public SourceOptions sourceOptions(Environment env) throws Exception {
    Path path = Paths.get(env.getRequiredProperty("RECONCILE_SOURCE_CONFIG"));
    Json.require(Files.size(path) <= 1024 * 1024, "Source config exceeds limit");
    SourceOptions options =
        Json.read(
            new String(Files.readAllBytes(path), StandardCharsets.UTF_8), SourceOptions.class);
    options.validate();
    return options;
  }
  /** 默认通过已有 HTTP 入口等待平台确认，认证、授权、幂等与普通 SDK 完全相同。 */
  @Bean
  public SourceProcessor sourceProcessor(SourceOptions options, Environment env) {
    String url = env.getRequiredProperty("RECONCILE_URL");
    Json.require(
        url.startsWith("http://") || url.startsWith("https://"), "HTTP platform URL required");
    int timeout = Integer.parseInt(env.getProperty("RECONCILE_TIMEOUT_MS", "3000"));
    Json.require(timeout >= 100 && timeout <= 30000, "Invalid platform timeout");
    return new SourceProcessor(
        options,
        new HttpEvidenceTransport(
            new HttpJsonClient(url, env.getRequiredProperty("RECONCILE_TOKEN"), timeout),
            "/evidence"));
  }
  /** 新建独立消费组；首次启动从保留期内最早位点消费，已存在组沿用 Broker 提交位点。 */
  @Bean(destroyMethod = "shutdown")
  public DefaultMQPushConsumer sourceConsumer(
      SourceOptions options, SourceProcessor processor, Environment env) throws Exception {
    DefaultMQPushConsumer consumer = new DefaultMQPushConsumer(options.consumerGroup);
    consumer.setNamesrvAddr(env.getRequiredProperty("ROCKETMQ_NAMESRV_ADDR"));
    consumer.setConsumeFromWhere(ConsumeFromWhere.CONSUME_FROM_FIRST_OFFSET);
    consumer.setConsumeThreadMin(options.consumerThreads);
    consumer.setConsumeThreadMax(options.consumerThreads);
    consumer.setConsumeMessageBatchMaxSize(1);
    consumer.setMaxReconsumeTimes(options.maxReconsumeTimes);
    consumer.setPullThresholdForQueue(100);
    consumer.setPullThresholdSizeForQueue(16);
    consumer.registerMessageListener(new SourceListener(options.topic, processor));
    try {
      consumer.subscribe(options.topic, "*");
      consumer.start();
      return consumer;
    } catch (Exception failure) {
      consumer.shutdown();
      throw failure;
    }
  }
}
