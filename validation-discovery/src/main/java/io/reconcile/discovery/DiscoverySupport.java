package io.reconcile.discovery;

import java.util.*;

/** 协议与注册中心的唯一支持矩阵；装配前校验，不支持时禁止网络启动和直连回退。 */
public final class DiscoverySupport {
  /** 固定此组件所需的依赖与配置；资源所有权遵循所属客户端或 Spring 生命周期。 */
  private DiscoverySupport() {}
  /** 每种注册中心允许使用的协议；原生注册格式只对对应框架开放。 */
  private static final Map<RegistryType, Set<TransportProtocol>> MATRIX;

  static {
    Map<RegistryType, Set<TransportProtocol>> m = new EnumMap<>(RegistryType.class);
    for (RegistryType t :
        Arrays.asList(
            RegistryType.NACOS,
            RegistryType.ZOOKEEPER,
            RegistryType.CONSUL,
            RegistryType.EUREKA,
            RegistryType.ETCD))
      m.put(t, Collections.unmodifiableSet(EnumSet.allOf(TransportProtocol.class)));
    m.put(RegistryType.SOFA, Collections.singleton(TransportProtocol.SOFA));
    m.put(RegistryType.TARS, Collections.singleton(TransportProtocol.TARS));
    MATRIX = Collections.unmodifiableMap(m);
  }
  /** 返回可供文档和配置页面展示的只读能力矩阵。 */
  public static Map<RegistryType, Set<TransportProtocol>> matrix() {
    return MATRIX;
  }
  /** 判断是否交由协议自身的注册 SDK 管理生命周期。 */
  public static boolean nativeRegistry(DiscoveryOptions o) {
    return o.getMode() == DiscoveryMode.REGISTRY
        && (o.getType() == RegistryType.SOFA || o.getType() == RegistryType.TARS);
  }
  /** 在创建线程、socket 或注册 SDK 前拒绝冲突和不支持的组合。 */
  public static void validate(TransportProtocol p, DiscoveryOptions o) {
    Objects.requireNonNull(p, "protocol");
    Objects.requireNonNull(o, "discovery");
    if (o.getMode() == null) throw new IllegalArgumentException("discovery.mode required");
    if (o.getMode() == DiscoveryMode.DIRECT) {
      if (o.getType() != null || present(o.getServerAddress()))
        throw new IllegalArgumentException("DIRECT conflicts with registry type/server-address");
      return;
    }
    if (o.getType() == null) throw new IllegalArgumentException("REGISTRY requires discovery.type");
    if (!MATRIX.get(o.getType()).contains(p))
      throw new IllegalArgumentException(
          "Unsupported discovery combination: "
              + p
              + " + "
              + o.getType()
              + "; allowed protocols="
              + MATRIX.get(o.getType()));
    if (nativeRegistry(o)) {
      if (present(o.getUsername()) || present(o.getPassword()) || present(o.getToken()))
        throw new IllegalArgumentException(
            "Native SOFA/TARS credential binding is not supported by this adapter");
      if (!"default".equals(o.getNamespace()) || !"DEFAULT_GROUP".equals(o.getGroup()))
        throw new IllegalArgumentException(
            "Native SOFA/TARS registries use alias/servant isolation, not generic namespace/group");
      if (o.getType() == RegistryType.SOFA) {
        try {
          Class.forName(
              "com.alipay.sofa.registry.client.api.RegistryClient",
              false,
              DiscoverySupport.class.getClassLoader());
        } catch (ClassNotFoundException e) {
          throw new IllegalArgumentException(
              "Missing validation-discovery-sofa for SOFARegistry", e);
        }
      }
    }
    if (!present(o.getServerAddress()))
      throw new IllegalArgumentException("REGISTRY requires server-address");
    for (String s : Arrays.asList(o.getServiceName(), o.getNamespace(), o.getGroup()))
      if (s == null || !s.matches("[A-Za-z0-9_.-]{1,100}") || s.contains("--"))
        throw new IllegalArgumentException(
            "service-name/namespace/group must be safe names without --");
    if (o.getType() == RegistryType.SOFA
        && !o.getServerAddress().matches("[A-Za-z0-9_.-]+:[0-9]{1,5}"))
      throw new IllegalArgumentException("SOFARegistry requires registry endpoint host:port");
    if (o.getType() == RegistryType.TARS && !o.getServerAddress().contains("@tcp -h "))
      throw new IllegalArgumentException("Tars Locator must be Object@tcp -h host -p port");
    if (present(o.getUsername()) != present(o.getPassword()))
      throw new IllegalArgumentException(
          "Registry username and password must be configured together");
    if (present(o.getToken())
        && o.getType() != RegistryType.CONSUL
        && o.getType() != RegistryType.ETCD)
      throw new IllegalArgumentException("Token authentication not supported for " + o.getType());
    if (o.getType() == RegistryType.CONSUL && present(o.getUsername()))
      throw new IllegalArgumentException("Consul uses ACL token, not username/password");
    if (o.getType() == RegistryType.ETCD && (present(o.getUsername()) || present(o.getPassword())))
      throw new IllegalArgumentException(
          "ETCD requires token; username/password login is not implemented");
    if (o.getTimeoutMs() < 1
        || o.getTimeoutMs() > 60000
        || o.getRefreshMs() < 100
        || o.getRefreshMs() > 60000
        || o.getLeaseSeconds() < 5
        || o.getLeaseSeconds() > 86400
        || (long) o.getRefreshMs() * 2 >= o.getLeaseSeconds() * 1000L
        || o.getMaxStaleMs() < 0
        || o.getMaxStaleMs() > 3600000
        || o.getMaxInstances() < 1
        || o.getMaxInstances() > 4096)
      throw new IllegalArgumentException(
          "Invalid discovery timeout/refresh/lease/cache/instance bounds");
  }
  /** 判断配置字符串是否非空。 */
  public static boolean present(String s) {
    return s != null && !s.trim().isEmpty();
  }
}
