package io.reconcile.distribution;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/** 平台发行包的原生注册默认开关：仅添加依赖不会连接 Spring Cloud 注册中心。 只属于服务端发行模块，不随 SDK 引入，不修改业务宿主的发现策略。 */
public final class NativeDiscoveryDefaults implements EnvironmentPostProcessor, Ordered {
  /**
   * 配置文件加载后补充最低优先级默认值。SPRING_CLOUD 模式使用 starter 默认行为； DIRECT/REGISTRY 默认禁用原生发现。部署方显式提供的 Spring
   * Cloud 属性仍优先。
   */
  @Override
  public void postProcessEnvironment(
      ConfigurableEnvironment environment, SpringApplication application) {
    if ("SPRING_CLOUD"
        .equalsIgnoreCase(
            environment.getProperty("validation.server.ingress.http.discovery.mode", "DIRECT")))
      return;
    Map<String, Object> defaults = new LinkedHashMap<>();
    defaults.put("spring.cloud.discovery.enabled", false);
    defaults.put("spring.cloud.service-registry.auto-registration.enabled", false);
    defaults.put("spring.cloud.consul.enabled", false);
    environment
        .getPropertySources()
        .addLast(new MapPropertySource("platformNativeDiscoveryDefaults", defaults));
  }
  /** 在 Boot ConfigData 及其他环境处理器之后读取最终模式。 */
  @Override
  public int getOrder() {
    return Ordered.LOWEST_PRECEDENCE;
  }
}
