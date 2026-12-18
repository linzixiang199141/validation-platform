package io.reconcile;

import static org.junit.Assert.*;

import io.reconcile.api.model.Models.*;
import io.reconcile.api.transport.EvidenceTransport;
import io.reconcile.sdk.capture.AsyncEvidencePublisher;
import io.reconcile.sdk.capture.CaptureBinding;
import io.reconcile.sdk.capture.Collector;
import io.reconcile.sdk.capture.DeliveryMetrics;
import io.reconcile.sdk.capture.DeliveryOptions;
import io.reconcile.sdk.context.ContextPropagation;
import io.reconcile.sdk.context.CorrelationScope;
import io.reconcile.spring.annotation.ReconcileCapture;
import io.reconcile.spring.config.CollectionOptions;
import java.util.*;
import org.junit.Test;
import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.*;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.*;

/** 验证 Boot starter 自动发现、默认不开启、开启后采集以及没有业务数据源要求。 */
public class BootCollectionTest {
  /** 模拟单个业务接口，用于验证代理调用。 */
  public interface Api {
    boolean calculate();
  }
  /** 业务实现只添加采集注解，无校验代码。 */
  public static class Limits implements Api {
    @ReconcileCapture(binding = "limit")
    public boolean calculate() {
      return true;
    }
  }
  /** 示例应用显式排除 Boot 数据源自动配置，证明采集链路不需要业务数据库。 */
  @Configuration
  @EnableAutoConfiguration(
      exclude = {org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration.class})
  public static class App {
    @Bean
    public CollectionOptions collectionOptions() {
      CollectionOptions o = new CollectionOptions();
      o.deliveryMode = DeliveryOptions.DeliveryMode.SYNC;
      o.workerThreads = 1;
      o.sendTimeoutMs = 2345;
      CaptureBinding b = new CaptureBinding();
      b.bindingId = "limit";
      b.appId = "trade-source";
      b.sceneId = "LIMIT_CHECK";
      b.planId = "plan";
      b.side = "CANDIDATE";
      o.bindings.add(b);
      return o;
    }

    @Bean
    public EvidenceTransport evidenceTransport() {
      return e -> new Receipt(e.eventId, "ACCEPTED");
    }

    @Bean
    public Api limits() {
      return new Limits();
    }
  }

  @Test
  public void starterCreatesCollectorWithoutDataSource() {
    try (ConfigurableApplicationContext c =
        new SpringApplicationBuilder(App.class)
            .web(WebApplicationType.NONE)
            .run("--reconcile.enabled=true", "--spring.main.banner-mode=off")) {
      assertTrue(c.getBean(ContextPropagation.class).channelIds().isEmpty());
      assertSame(c.getBean(DeliveryMetrics.class),
          c.getBean(io.reconcile.sdk.client.ReconcileClient.class).metrics());
      assertEquals(1, c.getBeansOfType(AsyncEvidencePublisher.class).size());
      assertTrue(c.getBeansOfType(javax.sql.DataSource.class).isEmpty());
      assertTrue(c.getBeansOfType(io.reconcile.engine.spi.RuleValidator.class).isEmpty());
      assertTrue(c.getBeansOfType(io.reconcile.worker.ValidatorRegistry.class).isEmpty());
      assertTrue(c.getBeansOfType(io.reconcile.worker.SceneValidationService.class).isEmpty());
      try (CorrelationScope scope = CorrelationScope.open("LIMIT_CHECK")) {
        assertTrue(c.getBean(Api.class).calculate());
      }
      assertEquals(1, c.getBean(DeliveryMetrics.class).delivered.get());
      assertEquals(1, c.getBean(DeliveryMetrics.class).synchronous.get());
      assertEquals(2345, c.getBean(AsyncEvidencePublisher.class).options().sendTimeoutMs);
      c.getBean(AsyncEvidencePublisher.class).close();
      assertEquals(1, c.getBean(DeliveryMetrics.class).delivered.get());
    }
  }

  @Test
  public void disabledStarterDoesNotCreateCollector() {
    try (ConfigurableApplicationContext c =
        new SpringApplicationBuilder(App.class)
            .web(WebApplicationType.NONE)
            .run("--reconcile.enabled=false", "--spring.main.banner-mode=off")) {
      assertTrue(c.getBeansOfType(Collector.class).isEmpty());
      assertTrue(c.getBeansOfType(ContextPropagation.class).isEmpty());
    }
  }
}
