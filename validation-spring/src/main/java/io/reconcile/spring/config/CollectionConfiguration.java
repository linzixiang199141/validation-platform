package io.reconcile.spring.config;

import io.reconcile.api.transport.EvidenceTransport;
import io.reconcile.sdk.capture.AsyncEvidencePublisher;
import io.reconcile.sdk.capture.Collector;
import io.reconcile.sdk.capture.DeliveryMetrics;
import io.reconcile.sdk.key.RuleKeyResolver;
import io.reconcile.spring.aop.CaptureAdvisor;
import org.springframework.context.annotation.*;

/** 普通 Spring Java 配置入口；使用方提供 CollectionOptions 和 EvidenceTransport 两个 Bean。 */
@Configuration
public class CollectionConfiguration {
  /** 注册 Spring 原生 Advisor 代理创建器；只启用 XML 或此 Java 配置中的一种。 */
  @Bean
  public static org.springframework.aop.framework.autoproxy.DefaultAdvisorAutoProxyCreator
      collectionAutoProxyCreator() {
    return new org.springframework.aop.framework.autoproxy.DefaultAdvisorAutoProxyCreator();
  }
  /** 每个容器独立的 SDK 指标，不使用全局静态计数。 */
  @Bean
  public DeliveryMetrics collectionMetrics() {
    return new DeliveryMetrics();
  }
  /** 装配跨进程上下文传递；实际中间件过滤器需调用该组件。 */
  @Bean
  public ContextPropagationFactory contextPropagation(CollectionOptions options) {
    return new ContextPropagationFactory(options);
  }
  /** 默认 JSON Pointer 关联键解析器；复杂映射可显式配置 Collector 使用其他实现。 */
  @Bean
  public RuleKeyResolver collectionKeyResolver() {
    return new RuleKeyResolver();
  }
  /** 有界异步发送器随 Spring 容器关闭而排空。 */
  @Bean(destroyMethod = "close")
  public AsyncEvidencePublisher collectionPublisher(
      EvidenceTransport transport, CollectionOptions options, DeliveryMetrics metrics) {
    return new AsyncEvidencePublisher(transport, options, metrics);
  }
  /** 构造纯采集 SDK，不加载数据库、校验器或反向 RPC 服务。 */
  @Bean
  public Collector collector(
      CollectionOptions options, RuleKeyResolver resolver, AsyncEvidencePublisher publisher) {
    return new Collector(options.bindings, resolver, publisher);
  }
  /** 显式采集门面与 AOP 共用 Collector 和指标，不创建额外线程池。 */
  @Bean
  public io.reconcile.sdk.client.ReconcileClient reconcileClient(Collector collector, DeliveryMetrics metrics) {
    return new io.reconcile.sdk.client.ReconcileClient(collector, metrics);
  }
  /** 同时启用注解和无注解方法配置的采集切面。 */
  @Bean
  public CaptureAdvisor collectionAdvisor(Collector collector, CollectionOptions options) {
    return new CaptureAdvisor(collector, options.methods, options.scopes);
  }
}
