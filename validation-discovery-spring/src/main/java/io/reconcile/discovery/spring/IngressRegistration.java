package io.reconcile.discovery.spring;

import io.reconcile.discovery.*;

/** Spring Bean 的 init/destroy 注册句柄；依赖协议 Server Bean 保证先监听、后注册、先摘除后停监听。 */
public final class IngressRegistration implements AutoCloseable {
  /** HTTP 或 RPC 入口的注册续约句柄。 */
  private final ServiceRegistration registration;
  /** DIRECT 与原生注册模式不创建公共目录客户端。 */
  public IngressRegistration(
      DiscoveryOptions o, TransportProtocol p, String host, int port, String alias)
      throws Exception {
    if (o.getMode() == DiscoveryMode.DIRECT || DiscoverySupport.nativeRegistry(o)) {
      registration = null;
      return;
    }
    ServiceInstance i =
        new ServiceInstance(
            java.util.UUID.randomUUID().toString(),
            DiscoverySupport.present(o.getAdvertiseHost()) ? o.getAdvertiseHost() : host,
            o.getAdvertisePort() > 0 ? o.getAdvertisePort() : port,
            p,
            alias,
            o.isSecure());
    registration = new ServiceRegistration(Registries.open(o, p), i, o.getRefreshMs());
  }
  /** 注册失败阻止容器启动，由 Spring 关闭已启动的协议服务器。 */
  public void start() throws Exception {
    if (registration != null) registration.start();
  }
  /** 先摘除服务；失败时注册中心租约仍会过期。 */
  public void close() {
    if (registration != null) registration.close();
  }
  /** 供健康诊断读取最近续约状态。 */
  public boolean isRenewalFailed() {
    return registration != null && registration.isRenewalFailed();
  }
}
