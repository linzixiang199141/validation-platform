package io.reconcile.rocketmq.server.config;

import org.springframework.boot.autoconfigure.condition.*;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.*;

/** 单租户可选消息入口；依赖存在且显式选择消息调度时才创建网络资源。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "validation.server.scheduling-mode", havingValue = "ROCKETMQ")
@Import(RocketMqServerAutoConfiguration.SingleTenant.class)
public class RocketMqServerAutoConfiguration {
  /** 多租户配置由 TenantRocketMqConfiguration 独立处理。 */
  @Configuration(proxyBeanMethods = false)
  @ConditionalOnProperty(
      name = "validation.server.tenancy.enabled",
      havingValue = "false",
      matchIfMissing = true)
  @Import(RocketMqServerConfiguration.class)
  public static class SingleTenant {
    /** 保留普通 Spring 使用方自行提供部署配置的能力。 */
    @Bean
    @ConditionalOnMissingBean(RocketMqServerOptions.class)
    @ConfigurationProperties(prefix = "validation.rocketmq")
    public RocketMqServerOptions rocketMqServerOptions() {
      return new RocketMqServerOptions();
    }
  }
}
