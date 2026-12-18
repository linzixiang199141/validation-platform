package io.reconcile.brpc.server;

import io.reconcile.brpc.BrpcEvidenceServer;
import io.reconcile.discovery.*;
import io.reconcile.discovery.spring.*;
import io.reconcile.rpc.EvidenceRpc;
import io.reconcile.rpc.server.RpcEndpointConfiguration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;

/** 独立服务端适配；enabled=false 时不创建监听器、执行池或注册服务。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "validation.server.ingress.brpc.enabled", havingValue = "true")
@Import(RpcEndpointConfiguration.class)
public class BrpcEvidenceServerConfiguration {

  /** 容器启动导出，停止释放；host 默认仅监听本机，外部开放由部署显式配置。 */
  @Bean(initMethod = "start", destroyMethod = "close")
  public BrpcEvidenceServer brpcEvidenceServer(
      EvidenceRpc endpoint,
      Environment environment,
      @Value("${validation.server.ingress.brpc.host:127.0.0.1}") String host,
      @Value("${validation.server.ingress.brpc.port:8002}") int port,
      @Value("${validation.server.ingress.brpc.alias:Reconcile.Evidence.Service}") String alias)
      throws Exception {
    DiscoveryOptions discovery =
        DiscoveryBindings.read(
            environment, "validation.server.ingress.brpc.discovery", TransportProtocol.BRPC);
    DiscoveryBindings.validateServer(discovery, TransportProtocol.BRPC, host, port);
    return new BrpcEvidenceServer(endpoint, host, port);
  }

  /** 依赖已启动的协议 Server；Spring 销毁顺序确保先摘除注册地址。 */
  @Bean(initMethod = "start", destroyMethod = "close")
  public IngressRegistration brpcRegistration(BrpcEvidenceServer server, Environment environment)
      throws Exception {
    String prefix = "validation.server.ingress.brpc";
    DiscoveryOptions options =
        DiscoveryBindings.read(environment, prefix + ".discovery", TransportProtocol.BRPC);
    return new IngressRegistration(
        options,
        TransportProtocol.BRPC,
        environment.getProperty(prefix + ".host", "127.0.0.1"),
        environment.getProperty(prefix + ".port", Integer.class, 8002),
        environment.getProperty(prefix + ".alias", "Reconcile.Evidence.Service"));
  }
}
