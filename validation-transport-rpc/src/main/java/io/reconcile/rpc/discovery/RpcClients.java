package io.reconcile.rpc.discovery;

import io.reconcile.discovery.*;
import io.reconcile.rpc.EvidenceRpc;
import java.util.*;

/** 普通 Java/Spring/Boot 共用的显式客户端工厂。 */
public final class RpcClients {
  /** 固定此组件所需的依赖与配置；资源所有权遵循所属客户端或 Spring 生命周期。 */
  private RpcClients() {}
  /** 校验协议矩阵、加载唯一插件，选择直连、公共目录或框架原生发现。 */
  public static ManagedEvidenceRpc connect(TransportProtocol protocol, RpcClientOptions options)
      throws Exception {
    options.validate(protocol);
    RpcClientProvider provider = null;
    for (RpcClientProvider p : ServiceLoader.load(RpcClientProvider.class))
      if (p.protocol() == protocol) {
        if (provider != null)
          throw new IllegalArgumentException("Duplicate protocol provider " + protocol);
        provider = p;
      }
    if (provider == null)
      throw new IllegalArgumentException("Missing client module for " + protocol);
    DiscoveryOptions d = options.getDiscovery().copy();
    if (d.getMode() == DiscoveryMode.DIRECT) return manage(provider.direct(options));
    if (DiscoverySupport.nativeRegistry(d)) return manage(provider.nativeRegistry(options));
    InstanceDirectory directory =
        new InstanceDirectory(Registries.open(d, protocol), d, protocol, options.getAlias());
    return new DiscoveryRpcClient(directory, provider, options.getTimeoutMs(), d.getMaxInstances());
  }

  /** 为直连或原生发现客户端添加统一、幂等的关闭句柄。 */
  private static ManagedEvidenceRpc manage(EvidenceRpc client) {
    return new ManagedEvidenceRpc() {
      /** 资源是否已关闭，用于禁止关闭后的调用并保证幂等释放。 */
      private volatile boolean closed;

      /** 执行一次上报并返回统一回执；不额外增加重试层，保持 SDK 的事件幂等语义。 */
      public String submit(String e) {
        if (closed) throw new IllegalStateException("RPC client closed");
        return client.submit(e);
      }

      /** 释放本对象拥有的注册或网络资源；调用方应在 Spring Bean 销毁时执行。 */
      public synchronized void close() {
        if (!closed) {
          closed = true;
          DiscoveryRpcClient.closeClient(client);
        }
      }
    };
  }
  /** 严格解析直连 host:port；服务别名由独立参数提供。 */
  public static ServiceInstance address(
      String address, TransportProtocol p, String alias, boolean secure) {
    java.net.URI uri = java.net.URI.create(address.contains("://") ? address : "tcp://" + address);
    if (uri.getUserInfo() != null
        || uri.getQuery() != null
        || uri.getFragment() != null
        || (uri.getPath() != null && !uri.getPath().isEmpty()))
      throw new IllegalArgumentException("RPC address must contain host:port only");
    return new ServiceInstance("direct", uri.getHost(), uri.getPort(), p, alias, secure);
  }
}
