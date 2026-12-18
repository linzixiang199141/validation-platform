package io.reconcile.discovery;
/** 注册中心插件；通过 ServiceLoader 发现，类路径缺少插件时启动失败。 */
public interface RegistryProvider {
  /** 此插件支持的注册中心。 */
  RegistryType type();
  /** 创建独立客户端；不隐式注册服务。 */
  RegistryClient open(DiscoveryOptions options, TransportProtocol protocol) throws Exception;
}
