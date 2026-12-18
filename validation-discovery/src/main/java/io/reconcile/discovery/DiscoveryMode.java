package io.reconcile.discovery;
/** 地址来源；DIRECT 不创建注册客户端，REGISTRY 必须通过选定注册中心发现。 */
public enum DiscoveryMode {
  DIRECT,
  REGISTRY
}
