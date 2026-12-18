package io.reconcile.discovery.spring;

import io.reconcile.discovery.*;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;

/** 普通 Spring 与 Boot 共用属性读取，使用环境属性绑定纯 Java 配置。 */
public final class DiscoveryBindings {
  /** 固定此组件所需的依赖与配置；资源所有权遵循所属客户端或 Spring 生命周期。 */
  private DiscoveryBindings() {}
  /** 读取指定协议的发现配置；未配置时返回 DIRECT。 */
  public static DiscoveryOptions read(
      Environment environment, String prefix, TransportProtocol protocol) {
    DiscoveryOptions o =
        Binder.get(environment)
            .bind(prefix, DiscoveryOptions.class)
            .orElseGet(DiscoveryOptions::new);
    DiscoverySupport.validate(protocol, o);
    return o;
  }
  /** 提前校验服务发布地址；动态端口只在 DIRECT 模式允许。 */
  public static void validateServer(
      DiscoveryOptions o, TransportProtocol p, String host, int port) {
    DiscoverySupport.validate(p, o);
    if (o.getMode() == DiscoveryMode.DIRECT) return;
    new ServiceInstance(
        "validation",
        DiscoverySupport.present(o.getAdvertiseHost()) ? o.getAdvertiseHost() : host,
        o.getAdvertisePort() > 0 ? o.getAdvertisePort() : port,
        p,
        "Reconcile.Evidence.Service",
        o.isSecure());
    if (DiscoverySupport.nativeRegistry(o)
        && ((DiscoverySupport.present(o.getAdvertiseHost()) && !o.getAdvertiseHost().equals(host))
            || (o.getAdvertisePort() > 0 && o.getAdvertisePort() != port)))
      throw new IllegalArgumentException(
          "Native registry requires advertised address to equal listener; use framework deployment for NAT");
    if (port <= 0) throw new IllegalArgumentException("REGISTRY requires a fixed listener port");
    if (o.isSecure())
      throw new IllegalArgumentException(
          "Auto-configured ingress does not configure TLS; use explicit TLS server integration");
  }
}
