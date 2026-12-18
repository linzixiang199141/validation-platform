package io.reconcile.server.config;

import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cloud.client.serviceregistry.AutoServiceRegistration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/** HTTP 的标准 Spring Cloud 注册模式；注册/续约/注销由宿主发现 starter 管理。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(
    name = "validation.server.ingress.http.discovery.mode",
    havingValue = "SPRING_CLOUD")
public class SpringCloudHttpRegistrationConfiguration {
  /** 所有单例创建后检查原生注册适配器，避免只设置模式却没有真实注册实现。 此检查保证装配存在，不替代注册中心可达性与健康验证。 */
  @Bean
  public SmartInitializingSingleton springCloudHttpRegistrationGuard(
      Environment env, ListableBeanFactory beans) {
    return () -> {
      String name = env.getProperty("spring.application.name");
      if (name == null || !name.matches("[A-Za-z0-9](?:[A-Za-z0-9.-]{0,148}[A-Za-z0-9])?"))
        throw new IllegalArgumentException(
            "SPRING_CLOUD HTTP requires valid spring.application.name");
      if (!env.getProperty("spring.cloud.discovery.enabled", Boolean.class, true)
          || !env.getProperty(
              "spring.cloud.service-registry.auto-registration.enabled", Boolean.class, true))
        throw new IllegalArgumentException(
            "SPRING_CLOUD HTTP requires native auto-registration enabled");
      String prefix = "validation.server.ingress.http.discovery.";
      String[] keys = {
        "type",
        "server-address",
        "service-name",
        "namespace",
        "group",
        "username",
        "password",
        "token",
        "timeout-ms",
        "refresh-ms",
        "lease-seconds",
        "max-stale-ms",
        "max-instances",
        "advertise-host",
        "advertise-port",
        "secure",
        "node-address",
        "application",
        "server-name"
      };
      for (String key : keys)
        if (env.containsProperty(prefix + key))
          throw new IllegalArgumentException(
              "SPRING_CLOUD HTTP uses native provider properties; remove discovery." + key);
      if (beans.getBeansOfType(AutoServiceRegistration.class).isEmpty())
        throw new IllegalArgumentException(
            "SPRING_CLOUD HTTP requires a native Spring Cloud discovery starter with AutoServiceRegistration");
    };
  }
}
