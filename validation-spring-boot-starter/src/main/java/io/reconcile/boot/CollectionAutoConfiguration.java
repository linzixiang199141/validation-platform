package io.reconcile.boot;

import io.reconcile.api.transport.EvidenceTransport;
import io.reconcile.sdk.capture.AsyncEvidencePublisher;
import io.reconcile.sdk.capture.Collector;
import io.reconcile.sdk.capture.DeliveryMetrics;
import io.reconcile.sdk.context.ContextPropagation;
import io.reconcile.sdk.context.ContextTransportAdapter;
import io.reconcile.sdk.key.ReconcileKeyResolver;
import io.reconcile.sdk.key.RuleKeyResolver;
import io.reconcile.spring.aop.CaptureAdvisor;
import io.reconcile.spring.config.CollectionOptions;
import io.reconcile.spring.config.CollectionOptionsLoader;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.*;
import org.springframework.context.annotation.*;
import org.springframework.core.io.Resource;

/** Boot 2 自动装配；只在提供上报通道且显式开启采集时生效，不创建 DataSource。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "reconcile.enabled", havingValue = "true")
public class CollectionAutoConfiguration {
  /** 从统一 JSON 配置读取绑定；业务可以自己提供同类型 Bean。 */
  @Bean
  @ConditionalOnMissingBean
  public CollectionOptions collectionOptions(
      @Value("${reconcile.config:classpath:reconcile.json}") Resource resource)
      throws java.io.IOException {
    return CollectionOptionsLoader.load(resource);
  }
  /** 发送和采集监控指标。 */
  @Bean
  @ConditionalOnMissingBean
  public DeliveryMetrics collectionMetrics() {
    return new DeliveryMetrics();
  }
  /** 上下文透传与发送通道独立配置，缺省全部关闭。 */
  @Bean
  @ConditionalOnMissingBean(ContextPropagation.class)
  public ContextPropagation contextPropagation(
      CollectionOptions options, org.springframework.beans.factory.ListableBeanFactory beans) {
    return new ContextPropagation(
        options.propagation, beans.getBeansOfType(ContextTransportAdapter.class).values());
  }
  /** 缺省关联规则，可被使用方复杂键解析 Bean 替换。 */
  @Bean
  @ConditionalOnMissingBean(ReconcileKeyResolver.class)
  public ReconcileKeyResolver collectionKeyResolver() {
    return new RuleKeyResolver();
  }
  /** 业务需提供 RocketMQ、原生 HTTP、OpenFeign 或可选 RPC 通道，缺少通道时启动失败以避免静默漏采。 */
  @Bean(destroyMethod = "close")
  @ConditionalOnMissingBean
  public AsyncEvidencePublisher collectionPublisher(
      EvidenceTransport transport, CollectionOptions options, DeliveryMetrics metrics) {
    return new AsyncEvidencePublisher(transport, options, metrics);
  }
  /** 自动组装采集器；调用方无需编写校验程序。 */
  @Bean
  @ConditionalOnMissingBean
  public Collector collector(
      CollectionOptions options, ReconcileKeyResolver resolver, AsyncEvidencePublisher publisher) {
    return new Collector(options.bindings, resolver, publisher);
  }
  /** 显式采集门面与 AOP 共用 Collector 和指标，不创建额外线程池。 */
  @Bean
  @ConditionalOnMissingBean
  public io.reconcile.sdk.client.ReconcileClient reconcileClient(Collector collector, DeliveryMetrics metrics) {
    return new io.reconcile.sdk.client.ReconcileClient(collector, metrics);
  }
  /** 创建普通 Spring Advisor，支持配置式与注解式 AOP。 */
  @Bean
  @ConditionalOnMissingBean
  public CaptureAdvisor collectionAdvisor(Collector collector, CollectionOptions options) {
    return new CaptureAdvisor(collector, options.methods, options.scopes);
  }
  /** 未存在自动代理创建器时启用原生 Advisor 代理，避免重复代理。 */
  @Bean
  @ConditionalOnMissingBean(
      org.springframework.aop.framework.autoproxy.AbstractAutoProxyCreator.class)
  public static org.springframework.aop.framework.autoproxy.DefaultAdvisorAutoProxyCreator
      collectionAutoProxyCreator() {
    return new org.springframework.aop.framework.autoproxy.DefaultAdvisorAutoProxyCreator();
  }
}
