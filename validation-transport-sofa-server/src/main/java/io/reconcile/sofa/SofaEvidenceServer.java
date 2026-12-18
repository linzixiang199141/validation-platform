package io.reconcile.sofa;

import com.alipay.sofa.rpc.config.*;
import io.reconcile.discovery.*;
import io.reconcile.rpc.EvidenceRpc;

/** SOFARPC Bolt 提供者，仅在显式启动时绑定端口。 */
public final class SofaEvidenceServer implements AutoCloseable {
  /** 独立提供者配置。 */
  private final ProviderConfig<EvidenceRpc> provider;
  /** 注入统一签名入口和资源组别名。 */
  public SofaEvidenceServer(EvidenceRpc endpoint, String host, int port, String alias) {
    this(endpoint, host, port, alias, new DiscoveryOptions());
  }
  /** SOFARegistry 模式使用框架原生注册；其他注册中心由平台目录 Bean 管理。 */
  public SofaEvidenceServer(
      EvidenceRpc endpoint, String host, int port, String alias, DiscoveryOptions discovery) {
    DiscoverySupport.validate(TransportProtocol.SOFA, discovery);
    ServerConfig s = new ServerConfig();
    s.setProtocol("bolt");
    s.setHost(host);
    s.setPort(port);
    s.setDaemon(true);
    provider = new ProviderConfig<>();
    provider.setInterfaceId(EvidenceRpc.class.getName());
    provider.setUniqueId(alias);
    provider.setRef(endpoint);
    provider.setServer(s);
    if (DiscoverySupport.nativeRegistry(discovery)) {
      if (discovery.getType() != RegistryType.SOFA)
        throw new IllegalArgumentException("SOFARPC requires SOFA registry");
      provider.setRegistry(
          new RegistryConfig()
              .setProtocol("sofa")
              .setAddress(discovery.getServerAddress())
              .setConnectTimeout(discovery.getTimeoutMs())
              .setTimeout(discovery.getTimeoutMs()));
    }
  }
  /** 显式导出。 */
  public void start() {
    try {
      provider.export();
    } catch (RuntimeException e) {
      close();
      throw e;
    }
  }
  /** 取消服务导出。 */
  public void close() {
    provider.unExport();
  }
}
