package io.reconcile.openfeign;

import java.util.Locale;
import org.springframework.core.env.Environment;

/** 仅作用于本平台 Feign 的选址策略，不改变其他 RPC 的地址模式。 */
public enum FeignDiscoveryMode {
  /** 固定 HTTP URL，保留已有默认行为。 */
  DIRECT,
  /** 由宿主 Spring Cloud DiscoveryClient / 实例供应器和 LoadBalancer 选址。 */
  SPRING_CLOUD,
  /** 使用本平台独立服务目录；兼容原 REGISTRY 配置名称。 */
  PLATFORM_REGISTRY;

  /** 平台 Feign 专用配置前缀。 */
  public static final String PREFIX = "validation.transport.openfeign";

  /** 解析配置，保留旧 REGISTRY 别名；未知值启动失败，不静默降级。 */
  public static FeignDiscoveryMode read(Environment env) {
    String mode =
        env.getProperty(PREFIX + ".discovery.mode", "DIRECT").trim().toUpperCase(Locale.ROOT);
    return "REGISTRY".equals(mode) ? PLATFORM_REGISTRY : valueOf(mode);
  }

  /** 在构造客户端前检查 URL、服务名和不同发现体系之间的配置冲突。 */
  public void validate(Environment env) {
    String url = env.getProperty(PREFIX + ".url");
    if (this == DIRECT && !present(url))
      throw new IllegalArgumentException("DIRECT OpenFeign requires url");
    if (this != DIRECT && present(url))
      throw new IllegalArgumentException(this + " OpenFeign conflicts with fixed url");
    if (this == SPRING_CLOUD) {
      String id = env.getProperty(PREFIX + ".service-id");
      if (!present(id) || !id.matches("[A-Za-z0-9](?:[A-Za-z0-9.-]{0,148}[A-Za-z0-9])?"))
        throw new IllegalArgumentException("SPRING_CLOUD requires a valid openfeign.service-id");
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
        if (env.containsProperty(PREFIX + ".discovery." + key))
          throw new IllegalArgumentException(
              "SPRING_CLOUD uses native spring.cloud configuration; remove openfeign.discovery."
                  + key);
      if (!env.getProperty("spring.cloud.discovery.enabled", Boolean.class, true)
          || !env.getProperty("spring.cloud.loadbalancer.enabled", Boolean.class, true))
        throw new IllegalArgumentException(
            "SPRING_CLOUD requires discovery and loadbalancer enabled");
    }
  }

  /** 判断配置是否含非空文本，不将凭据拼到报错中。 */
  private static boolean present(String value) {
    return value != null && !value.trim().isEmpty();
  }
}
