package io.reconcile.grpc.server;

import io.reconcile.discovery.*;
import io.reconcile.discovery.spring.*;
import io.reconcile.grpc.GrpcEvidenceServer;
import io.reconcile.rpc.EvidenceRpc;
import io.reconcile.rpc.server.RpcEndpointConfiguration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;

/** 独立服务端适配；enabled=false 时不创建监听器、执行池或注册服务。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "validation.server.ingress.grpc.enabled", havingValue = "true")
@Import(RpcEndpointConfiguration.class)
public class GrpcEvidenceServerConfiguration {
  /** gRPC 专用有界执行池，关闭适配器时由容器释放。 */
  @Bean(destroyMethod = "shutdownNow")
  public java.util.concurrent.ExecutorService grpcIngressExecutor() {
    return new java.util.concurrent.ThreadPoolExecutor(
        4,
        8,
        30,
        java.util.concurrent.TimeUnit.SECONDS,
        new java.util.concurrent.ArrayBlockingQueue<Runnable>(128));
  }

  /** 容器启动导出，停止释放；host 默认仅监听本机，外部开放由部署显式配置。 */
  @Bean(initMethod = "start", destroyMethod = "close")
  public GrpcEvidenceServer grpcEvidenceServer(
      EvidenceRpc endpoint,
      Environment environment,
      @Value("${validation.server.ingress.grpc.host:127.0.0.1}") String host,
      @Value("${validation.server.ingress.grpc.port:9091}") int port,
      @Value("${validation.server.ingress.grpc.alias:Reconcile.Evidence.Service}") String alias,
      @org.springframework.beans.factory.annotation.Qualifier("grpcIngressExecutor")
          java.util.concurrent.ExecutorService executor)
      throws Exception {
    DiscoveryOptions discovery =
        DiscoveryBindings.read(
            environment, "validation.server.ingress.grpc.discovery", TransportProtocol.GRPC);
    DiscoveryBindings.validateServer(discovery, TransportProtocol.GRPC, host, port);
    return new GrpcEvidenceServer(
        io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder.forAddress(
                new java.net.InetSocketAddress(host, port))
            .executor(executor),
        endpoint);
  }

  /** 依赖已启动的协议 Server；Spring 销毁顺序确保先摘除注册地址。 */
  @Bean(initMethod = "start", destroyMethod = "close")
  public IngressRegistration grpcRegistration(GrpcEvidenceServer server, Environment environment)
      throws Exception {
    String prefix = "validation.server.ingress.grpc";
    DiscoveryOptions options =
        DiscoveryBindings.read(environment, prefix + ".discovery", TransportProtocol.GRPC);
    return new IngressRegistration(
        options,
        TransportProtocol.GRPC,
        environment.getProperty(prefix + ".host", "127.0.0.1"),
        environment.getProperty(prefix + ".port", Integer.class, 9091),
        environment.getProperty(prefix + ".alias", "Reconcile.Evidence.Service"));
  }
}
