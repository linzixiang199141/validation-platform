package io.reconcile.sofa.server;

import io.reconcile.discovery.*;
import io.reconcile.discovery.spring.*;
import io.reconcile.rpc.EvidenceRpc;
import io.reconcile.rpc.server.RpcEndpointConfiguration;
import io.reconcile.sofa.SofaEvidenceServer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;

/** 独立服务端适配；enabled=false 时不创建监听器、执行池或注册服务。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "validation.server.ingress.sofa.enabled", havingValue = "true")
@Import(RpcEndpointConfiguration.class)
public class SofaEvidenceServerConfiguration {

  /** 容器启动导出，停止释放；host 默认仅监听本机，外部开放由部署显式配置。 */
  @Bean(initMethod = "start", destroyMethod = "close")
  public SofaEvidenceServer sofaEvidenceServer(
      EvidenceRpc endpoint,
      Environment environment,
      @Value("${validation.server.ingress.sofa.host:127.0.0.1}") String host,
      @Value("${validation.server.ingress.sofa.port:12200}") int port,
      @Value("${validation.server.ingress.sofa.alias:Reconcile.Evidence.Service}") String alias)
      throws Exception {
    DiscoveryOptions discovery =
        DiscoveryBindings.read(
            environment, "validation.server.ingress.sofa.discovery", TransportProtocol.SOFA);
    DiscoveryBindings.validateServer(discovery, TransportProtocol.SOFA, host, port);
    return new SofaEvidenceServer(endpoint, host, port, alias, discovery);
  }

  /** 依赖已启动的协议 Server；Spring 销毁顺序确保先摘除注册地址。 */
  @Bean(initMethod = "start", destroyMethod = "close")
  public IngressRegistration sofaRegistration(SofaEvidenceServer server, Environment environment)
      throws Exception {
    String prefix = "validation.server.ingress.sofa";
    DiscoveryOptions options =
        DiscoveryBindings.read(environment, prefix + ".discovery", TransportProtocol.SOFA);
    return new IngressRegistration(
        options,
        TransportProtocol.SOFA,
        environment.getProperty(prefix + ".host", "127.0.0.1"),
        environment.getProperty(prefix + ".port", Integer.class, 12200),
        environment.getProperty(prefix + ".alias", "Reconcile.Evidence.Service"));
  }
}
