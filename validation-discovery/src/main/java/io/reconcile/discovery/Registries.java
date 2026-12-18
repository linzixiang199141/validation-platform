package io.reconcile.discovery;

import java.util.*;

/** 注册插件解析入口；DIRECT 永远不会实例化注册中心客户端。 */
public final class Registries {
  /** 固定此组件所需的依赖与配置；资源所有权遵循所属客户端或 Spring 生命周期。 */
  private Registries() {}
  /** 查找恰好一个适配器；缺依赖时给出明确错误而非回退直连。 */
  public static RegistryClient open(DiscoveryOptions o, TransportProtocol p) throws Exception {
    DiscoverySupport.validate(p, o);
    if (o.getMode() != DiscoveryMode.REGISTRY || DiscoverySupport.nativeRegistry(o))
      throw new IllegalArgumentException(
          "Generic registry factory requires a common REGISTRY type");
    RegistryProvider selected = null;
    for (RegistryProvider provider : ServiceLoader.load(RegistryProvider.class))
      if (provider.type() == o.getType()) {
        if (selected != null)
          throw new IllegalArgumentException("Duplicate registry provider: " + o.getType());
        selected = provider;
      }
    if (selected == null)
      throw new IllegalArgumentException(
          "Missing registry module validation-discovery-"
              + o.getType().name().toLowerCase(Locale.ROOT));
    return selected.open(o.copy(), p.wire());
  }
}
