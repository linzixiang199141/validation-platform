package io.reconcile.compat;

import static org.junit.Assert.*;

import io.reconcile.api.model.Models.*;
import io.reconcile.api.transport.EvidenceTransport;
import io.reconcile.sdk.capture.AsyncEvidencePublisher;
import io.reconcile.sdk.capture.CaptureBinding;
import io.reconcile.sdk.capture.DeliveryMetrics;
import io.reconcile.sdk.capture.DeliveryOptions;
import io.reconcile.sdk.context.ContextCarrier;
import io.reconcile.sdk.context.ContextPropagation;
import io.reconcile.sdk.context.CorrelationScope;
import io.reconcile.sdk.context.PropagationOptions;
import io.reconcile.spring.annotation.ReconcileCapture;
import io.reconcile.spring.aop.CaptureAdvisor;
import io.reconcile.spring.aop.CaptureTiming;
import io.reconcile.spring.aop.MethodCapture;
import io.reconcile.spring.config.CollectionConfiguration;
import io.reconcile.spring.config.CollectionOptions;
import java.util.*;
import org.junit.*;
import org.springframework.beans.factory.xml.XmlBeanDefinitionReader;
import org.springframework.context.annotation.*;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.transaction.support.*;

/** 在 Spring 3.2/5.0/5.3 上验证同一套 XML 与 Java 配置；classpath 不含 Boot 或数据库。 */
public class ClassicSpringTest {
  /** 模拟业务接口，代理使用 JDK 动态代理以兼容旧 Spring。 */
  public interface LimitApi {
    boolean old(String id);

    boolean committed(String id);

    boolean failing(String id);
  }
  /** 注解和配置采集共同覆盖的业务 Bean。 */
  public static class Limits implements LimitApi {
    @ReconcileCapture(binding = "old")
    public boolean old(String id) {
      return true;
    }

    @ReconcileCapture(binding = "old", timing = CaptureTiming.AFTER_COMMIT)
    public boolean committed(String id) {
      return true;
    }

    @ReconcileCapture(binding = "old")
    public boolean failing(String id) {
      throw new IllegalStateException("business error");
    }
  }
  /** 容器装配样例，使用真实 Advisor 而非手动调用切面。 */
  @Configuration
  @Import(CollectionConfiguration.class)
  public static class AppConfig {
    @Bean
    public CollectionOptions collectionOptions() {
      return options();
    }

    @Bean
    public EvidenceTransport transport() {
      return new MemoryTransport();
    }

    @Bean
    public LimitApi limits() {
      return new Limits();
    }
  }
  /** 测试收集器在后台接收事件。 */
  public static class MemoryTransport implements EvidenceTransport {
    public final List<EvidenceEvent> events =
        Collections.synchronizedList(new ArrayList<EvidenceEvent>());

    public Receipt send(EvidenceEvent event) {
      events.add(event);
      return new Receipt(event.eventId, "ACCEPTED");
    }
  }
  /** 单场景绑定，业务侧不需要实现校验器。 */
  public static CollectionOptions options() {
    CollectionOptions o = new CollectionOptions();
    CaptureBinding b = new CaptureBinding();
    b.bindingId = "old";
    b.appId = "trade-source";
    b.sceneId = "LIMIT_CHECK";
    b.planId = "plan";
    b.side = "BASELINE";
    o.bindings.add(b);
    return o;
  }

  @Test
  public void javaConfigurationAndAnnotations() {
    AnnotationConfigApplicationContext ctx =
        new AnnotationConfigApplicationContext(AppConfig.class);
    try {
      assertTrue(ctx.getBean(ContextPropagation.class).channelIds().isEmpty());
      LimitApi api = ctx.getBean(LimitApi.class);
      MemoryTransport t = (MemoryTransport) ctx.getBean(EvidenceTransport.class);
      try (CorrelationScope scope = CorrelationScope.open("LIMIT_CHECK")) {
        assertTrue(api.old("x"));
        try {
          api.failing("x");
          fail();
        } catch (IllegalStateException expected) {
          assertEquals("business error", expected.getMessage());
        }
      }
      ctx.getBean(AsyncEvidencePublisher.class).close();
      assertEquals(2, t.events.size());
      assertEquals(t.events.get(0).matchKey, t.events.get(1).matchKey);
      assertTrue(t.events.get(0).executionError != null || t.events.get(1).executionError != null);
    } finally {
      ctx.close();
    }
  }

  @Test
  public void xmlConfigurationWorksWithoutBoot() {
    GenericApplicationContext ctx = new GenericApplicationContext();
    MemoryTransport transport = new MemoryTransport();
    CollectionOptions opts = options();
    opts.deliveryMode = DeliveryOptions.DeliveryMode.SYNC;
    opts.overflowPolicy = DeliveryOptions.OverflowPolicy.CALLER_RUNS;
    ctx.getBeanFactory().registerSingleton("collectionOptions", opts);
    ctx.getBeanFactory().registerSingleton("evidenceTransport", transport);
    XmlBeanDefinitionReader reader = new XmlBeanDefinitionReader(ctx);
    reader.loadBeanDefinitions("classpath:META-INF/reconcile/collection.xml");
    ctx.registerBeanDefinition(
        "limits", new org.springframework.beans.factory.support.RootBeanDefinition(Limits.class));
    ctx.refresh();
    try {
      try (CorrelationScope scope = CorrelationScope.open("LIMIT_CHECK")) {
        ctx.getBean(LimitApi.class).old("x");
      }
      assertEquals(1, transport.events.size());
      assertEquals(1, ctx.getBean(DeliveryMetrics.class).synchronous.get());
      assertEquals(
          DeliveryOptions.OverflowPolicy.CALLER_RUNS,
          ctx.getBean(AsyncEvidencePublisher.class).options().overflowPolicy);
      ctx.getBean(AsyncEvidencePublisher.class).close();
      assertEquals(1, transport.events.size());
    } finally {
      ctx.close();
    }
  }

  @Test
  public void rollbackDoesNotPublishAndCommitDoes() {
    AnnotationConfigApplicationContext ctx =
        new AnnotationConfigApplicationContext(AppConfig.class);
    try {
      assertTrue(ctx.getBean(ContextPropagation.class).channelIds().isEmpty());
      LimitApi api = ctx.getBean(LimitApi.class);
      MemoryTransport t = (MemoryTransport) ctx.getBean(EvidenceTransport.class);
      try (CorrelationScope scope = CorrelationScope.open("LIMIT_CHECK")) {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.initSynchronization();
        api.committed("rollback");
        for (TransactionSynchronization s : TransactionSynchronizationManager.getSynchronizations())
          s.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
        if (TransactionSynchronizationManager.isSynchronizationActive())
          TransactionSynchronizationManager.clearSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(false);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.initSynchronization();
        api.committed("commit");
        for (TransactionSynchronization s : TransactionSynchronizationManager.getSynchronizations())
          s.afterCommit();
        if (TransactionSynchronizationManager.isSynchronizationActive())
          TransactionSynchronizationManager.clearSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(false);
      }
      ctx.getBean(AsyncEvidencePublisher.class).close();
      assertEquals(1, t.events.size());
    } finally {
      if (TransactionSynchronizationManager.isSynchronizationActive())
        TransactionSynchronizationManager.clearSynchronization();
      TransactionSynchronizationManager.setActualTransactionActive(false);
      ctx.close();
    }
  }

  @Test
  public void noBootOrStoreDependency() {
    try {
      Class.forName("org.springframework.boot.SpringApplication");
      fail("Boot must not leak into classic SDK");
    } catch (ClassNotFoundException expected) {
    }
    try {
      Class.forName("io.reconcile.store.Database");
      fail("DB must not leak into SDK");
    } catch (ClassNotFoundException expected) {
    }
  }

  /** 无注解业务接口，验证完整方法签名配置和入口关联。 */
  public interface PlainApi {
    boolean compute(String id);
  }
  /** 不依赖任何 SDK 注解的已有业务 Bean。 */
  public static class PlainLimits implements PlainApi {
    /** 返回已有业务结果，SDK 通过配置采集。 */
    public boolean compute(String id) {
      return true;
    }
  }
  /** 通过配置为同一方法建立关联并采集，重载签名必须明确。 */
  @Test
  public void configuredMethodNeedsNoAnnotations() throws Exception {
    CollectionOptions opts = options();
    String signature =
        CaptureAdvisor.signature(
            PlainLimits.class, PlainLimits.class.getMethod("compute", String.class));
    opts.methods.put(signature, new MethodCapture("old", CaptureTiming.RETURN));
    opts.scopes.put(signature, "LIMIT_CHECK");
    PropagationOptions.Channel channel = new PropagationOptions.Channel();
    channel.mode = PropagationOptions.Mode.EXPLICIT;
    channel.scenes.add("LIMIT_CHECK");
    opts.propagation.channels.put("limit-rpc", channel);
    GenericApplicationContext ctx = new GenericApplicationContext();
    MemoryTransport transport = new MemoryTransport();
    ctx.getBeanFactory().registerSingleton("collectionOptions", opts);
    ctx.getBeanFactory().registerSingleton("evidenceTransport", transport);
    new XmlBeanDefinitionReader(ctx)
        .loadBeanDefinitions("classpath:META-INF/reconcile/collection.xml");
    ctx.registerBeanDefinition(
        "plainLimits",
        new org.springframework.beans.factory.support.RootBeanDefinition(PlainLimits.class));
    ctx.refresh();
    try {
      Map<String, String> headers = new HashMap<String, String>();
      headers.put(ContextCarrier.SCENE, "LIMIT_CHECK");
      headers.put(ContextCarrier.KEY, "upstream-operation");
      try (CorrelationScope inbound =
          ctx.getBean(ContextPropagation.class).restore("limit-rpc", headers)) {
        assertTrue(ctx.getBean(PlainApi.class).compute("op"));
      }
      assertNull(CorrelationScope.current());
      ctx.getBean(AsyncEvidencePublisher.class).close();
      assertEquals(1, transport.events.size());
      assertEquals("upstream-operation", transport.events.get(0).matchKey);
    } finally {
      ctx.close();
    }
  }
  /** 验证旧版 Spring XML 可以创建文件 Publisher，无 Boot 与业务数据源依赖。 */
  @Test
  public void fileBufferInClassicXml() throws Exception {
    final java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("classic-file-buffer-");
    GenericApplicationContext ctx = new GenericApplicationContext();
    CollectionOptions opts = options();
    opts.deliveryMode = DeliveryOptions.DeliveryMode.ASYNC;
    opts.fileBuffer.enabled = true;
    opts.fileBuffer.directory = dir.toString();
    opts.fileBuffer.queueIdentity = "classic.spring.trade";
    opts.fileBuffer.minFreeBytes = 0;
    ctx.getBeanFactory().registerSingleton("collectionOptions", opts);
    ctx.getBeanFactory()
        .registerSingleton(
            "evidenceTransport",
            new EvidenceTransport() {
              /** 离线事件应留在文件中，不阻断业务调用。 */
              public Receipt send(EvidenceEvent e) throws java.io.IOException {
                throw new java.io.IOException("offline");
              }
            });
    new XmlBeanDefinitionReader(ctx)
        .loadBeanDefinitions("classpath:META-INF/reconcile/collection.xml");
    ctx.registerBeanDefinition(
        "limits", new org.springframework.beans.factory.support.RootBeanDefinition(Limits.class));
    ctx.refresh();
    try {
      try (CorrelationScope scope = CorrelationScope.open("LIMIT_CHECK")) {
        ctx.getBean(LimitApi.class).old("file");
      }
      assertEquals(1, ctx.getBean(DeliveryMetrics.class).filePersisted.get());
    } finally {
      ctx.close();
      java.nio.file.DirectoryStream<java.nio.file.Path> entries =
          java.nio.file.Files.newDirectoryStream(dir);
      try {
        for (java.nio.file.Path file : entries) java.nio.file.Files.delete(file);
      } finally {
        entries.close();
      }
      java.nio.file.Files.delete(dir);
    }
  }
}
