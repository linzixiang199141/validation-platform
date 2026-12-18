package io.reconcile.openfeign;

import feign.*;
import feign.codec.ErrorDecoder;
import io.reconcile.api.exception.ProtocolException;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;

/** 仅由此 Feign 客户端子容器加载；避免全局修改使用方其他客户端。 */
public class EvidenceFeignConfiguration {
  /**
   * 三种模式仅在当前 Feign 子容器选用客户端。SPRING_CLOUD 复用父容器的 LoadBalancerClient 与工厂，保留宿主实例供应器、分区及生命周期扩展；不创建平台目录。
   */
  @Bean(destroyMethod = "")
  public Client evidenceHttpClient(
      org.springframework.core.env.Environment environment,
      org.springframework.beans.factory.ObjectProvider<
              org.springframework.cloud.client.loadbalancer.LoadBalancerClient>
          balancers,
      org.springframework.beans.factory.ObjectProvider<
              org.springframework.cloud.loadbalancer.support.LoadBalancerClientFactory>
          factories)
      throws Exception {
    FeignDiscoveryMode mode = FeignDiscoveryMode.read(environment);
    mode.validate(environment);
    Client delegate = new Client.Default(null, null);
    if (mode == FeignDiscoveryMode.SPRING_CLOUD) {
      org.springframework.cloud.client.loadbalancer.LoadBalancerClient balancer =
          balancers.getIfAvailable();
      org.springframework.cloud.loadbalancer.support.LoadBalancerClientFactory factory =
          factories.getIfAvailable();
      if (balancer == null || factory == null)
        throw new IllegalArgumentException(
            "SPRING_CLOUD requires Spring Cloud LoadBalancerClient and LoadBalancerClientFactory; import LoadBalancer auto-configuration");
      // 使用官方无重试包装，SDK 控制重试；不覆盖父容器或其他 Feign 客户端的 Client。
      return new org.springframework.cloud.openfeign.loadbalancer.FeignBlockingLoadBalancerClient(
          delegate, balancer, factory);
    }
    java.util.Map<String, Object> normalized =
        java.util.Collections.singletonMap(
            FeignDiscoveryMode.PREFIX + ".discovery.mode",
            mode == FeignDiscoveryMode.DIRECT ? "DIRECT" : "REGISTRY");
    org.springframework.boot.context.properties.source.ConfigurationPropertySource first =
        new org.springframework.boot.context.properties.source.MapConfigurationPropertySource(
            normalized);
    java.util.List<org.springframework.boot.context.properties.source.ConfigurationPropertySource>
        sources = new java.util.ArrayList<>();
    sources.add(first);
    org.springframework.boot.context.properties.source.ConfigurationPropertySources.get(environment)
        .forEach(sources::add);
    io.reconcile.discovery.DiscoveryOptions o =
        new org.springframework.boot.context.properties.bind.Binder(
                sources,
                new org.springframework.boot.context.properties.bind
                    .PropertySourcesPlaceholdersResolver(environment))
            .bind(
                FeignDiscoveryMode.PREFIX + ".discovery",
                io.reconcile.discovery.DiscoveryOptions.class)
            .orElseGet(io.reconcile.discovery.DiscoveryOptions::new);
    io.reconcile.discovery.DiscoverySupport.validate(
        io.reconcile.discovery.TransportProtocol.OPENFEIGN, o);
    if (mode == FeignDiscoveryMode.DIRECT) return delegate;
    return new DiscoveryFeignClient(
        new io.reconcile.discovery.InstanceDirectory(
            io.reconcile.discovery.Registries.open(
                o, io.reconcile.discovery.TransportProtocol.OPENFEIGN),
            o,
            io.reconcile.discovery.TransportProtocol.OPENFEIGN,
            "Reconcile.Evidence.Service"),
        delegate);
  }
  /** 显式销毁包装客户端；原生 HTTP delegate 不拥有需要关闭的专用池。 */
  @Bean
  public org.springframework.beans.factory.DisposableBean discoveryFeignCleanup(
      Client evidenceHttpClient) {
    return () -> {
      if (evidenceHttpClient instanceof DiscoveryFeignClient)
        ((DiscoveryFeignClient) evidenceHttpClient).close();
    };
  }

  /** SDK 统一控制重试，Feign 不额外重试，保留原始事件标识。 */
  @Bean
  public Retryer evidenceRetryer() {
    return Retryer.NEVER_RETRY;
  }
  /** 有界连接/响应时间并禁止自动重定向，避免向其他主机转发凭据。 */
  @Bean
  public Request.Options evidenceOptions(
      @Value("${validation.transport.openfeign.connect-timeout-ms:1000}") int connect,
      @Value("${validation.transport.openfeign.read-timeout-ms:3000}") int read) {
    if (connect <= 0 || read <= 0)
      throw new IllegalArgumentException("Positive Feign timeouts required");
    return new Request.Options(connect, TimeUnit.MILLISECONDS, read, TimeUnit.MILLISECONDS, false);
  }
  /** 保留平台拒绝状态码，不将失败回执伪装成成功，也不输出响应中的敏感正文。 */
  @Bean
  public ErrorDecoder evidenceErrorDecoder() {
    return (method, response) ->
        new ProtocolException(response.status(), "Platform HTTP rejected: " + response.status());
  }
}
