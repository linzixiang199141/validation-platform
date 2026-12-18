package io.reconcile.tars;

import io.reconcile.discovery.*;
import io.reconcile.rpc.EvidenceRpc;
import io.reconcile.rpc.discovery.*;

/** 协议发现插件；普通直连与注册目录复用同一原生网络客户端。 */
public final class TarsClientProvider implements RpcClientProvider {
  /** 返回该插件实际使用的网络协议，供客户端工厂按类型选择。 */
  public TransportProtocol protocol() {
    return TransportProtocol.TARS;
  }

  /** 创建原生协议直连客户端；超时和别名来自已校验的固定配置。 */
  public EvidenceRpc direct(ServiceInstance i, int timeout) {
    com.qq.tars.client.CommunicatorConfig c = new com.qq.tars.client.CommunicatorConfig();
    c.setConnectTimeout(timeout)
        .setSyncInvokeTimeout(timeout)
        .setModuleName("reconcile-" + java.util.UUID.randomUUID());
    return new TarsEvidenceClient(
        com.qq.tars.client.CommunicatorFactory.getInstance().getCommunicator(c),
        i.alias + "@tcp -h " + i.host + " -p " + i.port,
        true);
  }

  /** 创建原生协议直连客户端；超时和别名来自已校验的固定配置。 */
  public EvidenceRpc direct(RpcClientOptions o) {
    return direct(
        RpcClients.address(o.getAddress(), protocol(), o.getAlias(), o.getDiscovery().isSecure()),
        o.getTimeoutMs());
  }

  /** 调用框架原生注册发现能力；仅支持矩阵中明确允许的专属注册中心。 */
  public EvidenceRpc nativeRegistry(RpcClientOptions o) {
    if (o.getAlias().contains("@"))
      throw new IllegalArgumentException(
          "Tars registry requires servant name without direct endpoint");
    com.qq.tars.client.CommunicatorConfig c = new com.qq.tars.client.CommunicatorConfig();
    c.setLocator(o.getDiscovery().getServerAddress())
        .setConnectTimeout(o.getTimeoutMs())
        .setSyncInvokeTimeout(o.getTimeoutMs())
        .setRefreshEndpointInterval(o.getDiscovery().getRefreshMs())
        .setModuleName("reconcile-" + java.util.UUID.randomUUID());
    return new TarsEvidenceClient(
        com.qq.tars.client.CommunicatorFactory.getInstance().getCommunicator(c),
        o.getAlias(),
        true);
  }
}
