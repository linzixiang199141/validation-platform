package io.reconcile;

import static org.junit.Assert.*;

import io.reconcile.api.model.Models.*;
import io.reconcile.api.transport.EvidenceTransport;
import io.reconcile.sdk.capture.*;
import io.reconcile.sdk.client.ReconcileClient;
import io.reconcile.spring.config.CollectionConfiguration;
import io.reconcile.spring.config.CollectionOptions;
import java.util.*;
import org.junit.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.beans.factory.xml.XmlBeanDefinitionReader;

/** 验证门面自动装配及普通 Spring/XML 的同一采集器共享关系。 */
public class ReconcileClientTest {
  /** 显式采集使用字段关联，不依赖调用线程必须先建立上下文。 */
  private static CollectionOptions options() {
    CollectionOptions options = new CollectionOptions();
    options.deliveryMode = DeliveryOptions.DeliveryMode.SYNC;
    CaptureBinding binding = new CaptureBinding();
    binding.bindingId = "limit"; binding.appId = "trade-source";
    binding.sceneId = "LIMIT_CHECK"; binding.planId = "plan"; binding.side = "CANDIDATE";
    binding.correlationMode = CaptureBinding.CorrelationMode.RULE;
    binding.keyPaths.put("operation", "/args/0/id");
    options.bindings.add(binding);
    return options;
  }

  /** 普通 Spring 宿主只提供既有通道和采集配置。 */
  @Configuration @Import(CollectionConfiguration.class)
  public static class App {
    @Bean public CollectionOptions collectionOptions() { return options(); }
    @Bean public EvidenceTransport evidenceTransport() { return event -> new Receipt("case", "ACCEPTED"); }
  }

  /** 门面和切面共享指标，门面 close 不得关闭 Spring 所拥有的投递器。 */
  private void verify(ReconcileClient client, DeliveryMetrics metrics) {
    assertSame(metrics, client.metrics());
    assertTrue(client.capture("limit", new Object[]{Collections.singletonMap("id", "r1")}, true));
    client.close();
    assertTrue(client.capture("limit", new Object[]{Collections.singletonMap("id", "r2")}, true));
    assertEquals(2, metrics.delivered.get());
    assertFalse(client.capture("limit", new Object[]{Collections.emptyMap()}, true));
    assertEquals(1, metrics.captureFailed.get());
  }

  @Test public void ordinarySpringSharesCollectorAndMetrics() {
    try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(App.class)) {
      assertEquals(1, context.getBeansOfType(AsyncEvidencePublisher.class).size());
      verify(context.getBean(ReconcileClient.class), context.getBean(DeliveryMetrics.class));
    }
  }

  @Test public void xmlSharesCollectorAndMetrics() {
    try (GenericApplicationContext context = new GenericApplicationContext()) {
      context.getBeanFactory().registerSingleton("collectionOptions", options());
      context.getBeanFactory().registerSingleton("evidenceTransport", (EvidenceTransport) event -> new Receipt("case", "ACCEPTED"));
      new XmlBeanDefinitionReader(context).loadBeanDefinitions("classpath:META-INF/reconcile/collection.xml");
      context.refresh();
      verify(context.getBean(ReconcileClient.class), context.getBean(DeliveryMetrics.class));
    }
  }

  @Test public void standaloneClientOwnsPublisher() {
    try (ReconcileClient client = ReconcileClient.create(options().bindings,
        event -> new Receipt("case", "ACCEPTED"), options())) {
      assertTrue(client.capture("limit", new Object[]{Collections.singletonMap("id", "r1")}, true));
      assertEquals(1, client.metrics().delivered.get());
      client.close();
      assertFalse(client.capture("limit", new Object[]{Collections.singletonMap("id", "r1")}, true));
    }
  }
}
