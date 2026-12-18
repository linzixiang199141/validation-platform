package io.reconcile.rocketmq.server.tenant;

import io.reconcile.engine.operator.RuleOperatorRegistry;
import io.reconcile.server.tenant.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.*;

/** 多租户消息入口，只有租户模式和 ROCKETMQ 调度同时开启才创建。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "validation.server.tenancy.enabled", havingValue = "true")
@EnableConfigurationProperties(TenantRocketMqProperties.class)
public class TenantRocketMqConfiguration {
  /** 显式选择 MQ 时独立创建各租户客户端及监听器。 */
  @Bean(destroyMethod = "close")
  @ConditionalOnProperty(name = "validation.server.scheduling-mode", havingValue = "ROCKETMQ")
  public TenantRocketMqRuntime tenantRocketMqRuntime(
      TenantProperties p,
      TenantRocketMqProperties mq,
      TenantRegistry registry,
      TenantResources resources,
      RuleOperatorRegistry operators,
      org.springframework.context.ApplicationContext context)
      throws Exception {
    return new TenantRocketMqRuntime(
        p,
        mq,
        registry,
        resources,
        operators,
        context.getBeansOfType(io.reconcile.engine.spi.RuleExecutor.class));
  }
}
