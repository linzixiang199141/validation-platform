package io.reconcile.sofa;

import io.reconcile.discovery.*;
import io.reconcile.rpc.EvidenceRpc;
import io.reconcile.rpc.discovery.*;

/** 协议发现插件；普通直连与注册目录复用同一原生网络客户端。 */
public final class SofaClientProvider implements RpcClientProvider {
  /** 返回该插件实际使用的网络协议，供客户端工厂按类型选择。 */
  public TransportProtocol protocol() {
    return TransportProtocol.SOFA;
  }

  /** 创建原生协议直连客户端；超时和别名来自已校验的固定配置。 */
  public EvidenceRpc direct(ServiceInstance i, int timeout) {
    return SofaEvidenceClient.connect("bolt://" + i.authority(), i.alias, timeout);
  }

  /** 创建原生协议直连客户端；超时和别名来自已校验的固定配置。 */
  public EvidenceRpc direct(RpcClientOptions o) {
    return direct(
        RpcClients.address(o.getAddress(), protocol(), o.getAlias(), o.getDiscovery().isSecure()),
        o.getTimeoutMs());
  }

  /** 调用框架原生注册发现能力；仅支持矩阵中明确允许的专属注册中心。 */
  public EvidenceRpc nativeRegistry(RpcClientOptions o) {
    com.alipay.sofa.rpc.config.RegistryConfig r =
        new com.alipay.sofa.rpc.config.RegistryConfig()
            .setProtocol("sofa")
            .setAddress(o.getDiscovery().getServerAddress())
            .setConnectTimeout(o.getDiscovery().getTimeoutMs())
            .setTimeout(o.getDiscovery().getTimeoutMs());
    com.alipay.sofa.rpc.config.ConsumerConfig<EvidenceRpc> c =
        new com.alipay.sofa.rpc.config.ConsumerConfig<>();
    c.setInterfaceId(EvidenceRpc.class.getName());
    c.setProtocol("bolt");
    c.setUniqueId(o.getAlias());
    c.setRegistry(r);
    c.setTimeout(o.getTimeoutMs());
    c.setRetries(0);
    c.setInJVM(false);
    return new SofaEvidenceClient(c);
  }
}
