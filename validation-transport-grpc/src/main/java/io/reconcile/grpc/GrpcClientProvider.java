package io.reconcile.grpc;

import io.reconcile.discovery.*;
import io.reconcile.rpc.EvidenceRpc;
import io.reconcile.rpc.discovery.*;

/** 协议发现插件；普通直连与注册目录复用同一原生网络客户端。 */
public final class GrpcClientProvider implements RpcClientProvider {
  /** 返回该插件实际使用的网络协议，供客户端工厂按类型选择。 */
  public TransportProtocol protocol() {
    return TransportProtocol.GRPC;
  }

  /** 创建原生协议直连客户端；超时和别名来自已校验的固定配置。 */
  public EvidenceRpc direct(ServiceInstance i, int timeout) {
    io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder b =
        io.grpc.netty.shaded.io.grpc.netty.NettyChannelBuilder.forAddress(i.host, i.port)
            .disableRetry();
    if (!i.secure) b.usePlaintext();
    return new GrpcEvidenceClient(b.build(), timeout);
  }

  /** 创建原生协议直连客户端；超时和别名来自已校验的固定配置。 */
  public EvidenceRpc direct(RpcClientOptions o) {
    return direct(
        RpcClients.address(o.getAddress(), protocol(), o.getAlias(), o.getDiscovery().isSecure()),
        o.getTimeoutMs());
  }
}
