package io.reconcile.discovery;
/** 注册中心类型；SOFA 与 TARS 由对应 RPC 原生适配，其余使用平台统一服务目录。 */
public enum RegistryType {
  NACOS,
  ZOOKEEPER,
  CONSUL,
  EUREKA,
  ETCD,
  SOFA,
  TARS
}
