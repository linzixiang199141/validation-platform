package io.reconcile.dubbo.server;

import io.reconcile.discovery.*;
import io.reconcile.discovery.spring.*;
import io.reconcile.dubbo.DubboEvidenceServer;
import io.reconcile.rpc.EvidenceRpc;
import io.reconcile.rpc.server.RpcEndpointConfiguration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;

/** 独立服务端适配；enabled=false 时不创建监听器、执行池或注册服务。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "validation.server.ingress.dubbo.enabled", havingValue = "true")
@Import(RpcEndpointConfiguration.class)
public class DubboEvidenceServerConfiguration {

  /** 容器启动导出，停止释放；Dubbo 会规范化 loopback 地址，部署必须指定可达网卡 IP 并配置网络访问边界。 */
  @Bean(initMethod = "start", destroyMethod = "close")
  public DubboEvidenceServer dubboEvidenceServer(
      EvidenceRpc endpoint,
      Environment environment,
      @Value("${validation.server.ingress.dubbo.host:127.0.0.1}") String host,
      @Value("${validation.server.ingress.dubbo.port:20880}") int port,
      @Value("${validation.server.ingress.dubbo.alias:Reconcile.Evidence.Service}") String alias)
      throws Exception {
    DiscoveryOptions discovery =
        DiscoveryBindings.read(
            environment, "validation.server.ingress.dubbo.discovery", TransportProtocol.DUBBO);
    DiscoveryBindings.validateServer(discovery, TransportProtocol.DUBBO, host, port);
    return new DubboEvidenceServer(endpoint, host, port, alias);
  }

  /** 依赖已启动的协议 Server；Spring 销毁顺序确保先摘除注册地址。 */
  @Bean(initMethod = "start", destroyMethod = "close")
  public IngressRegistration dubboRegistration(DubboEvidenceServer server, Environment environment)
      throws Exception {
    String prefix = "validation.server.ingress.dubbo";
    DiscoveryOptions options =
        DiscoveryBindings.read(environment, prefix + ".discovery", TransportProtocol.DUBBO);
    return new IngressRegistration(
        options,
        TransportProtocol.DUBBO,
        environment.getProperty(prefix + ".host", "127.0.0.1"),
        environment.getProperty(prefix + ".port", Integer.class, 20880),
        environment.getProperty(prefix + ".alias", "Reconcile.Evidence.Service"));
  }
}
