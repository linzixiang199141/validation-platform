package io.reconcile;

import io.reconcile.grpc.GrpcEvidenceServer;
import io.reconcile.rpc.EvidenceRpc;
import io.reconcile.thrift.ThriftEvidenceServer;
import org.springframework.context.ApplicationContext;

/** 为跨语言验收装配真实协议入口；动态端口、容器真实认证入口，不使用协议 mock。 */
final class RpcTestIngress implements AutoCloseable {
  /** 实际随机监听端口，HTTP 模式为零。 */
  final int port;
  /** 当前协议服务，随隔离平台关闭。 */
  private final AutoCloseable server;
  /** 仅测试夹具选择协议，生产装配仍由各协议 Spring 配置提供。 */
  RpcTestIngress(ApplicationContext context, String protocol) throws Exception {
    if ("GRPC".equals(protocol)) {
      GrpcEvidenceServer s =
          new GrpcEvidenceServer(
              io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder.forAddress(
                  new java.net.InetSocketAddress("127.0.0.1", 0)),
              context.getBean(EvidenceRpc.class));
      s.start();
      server = s;
      port = s.port();
    } else if ("THRIFT".equals(protocol)) {
      ThriftEvidenceServer s =
          new ThriftEvidenceServer(context.getBean(EvidenceRpc.class), "127.0.0.1", 0);
      s.start();
      server = s;
      port = s.port();
    } else {
      server = null;
      port = 0;
    }
  }
  /** 释放监听器，避免干扰 IDEA 或其他测试。 */
  public void close() throws Exception {
    if (server != null) server.close();
  }
}
