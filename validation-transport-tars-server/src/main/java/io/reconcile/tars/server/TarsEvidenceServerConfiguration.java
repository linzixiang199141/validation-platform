package io.reconcile.tars.server;

import io.reconcile.discovery.*;
import io.reconcile.discovery.spring.*;
import io.reconcile.rpc.EvidenceRpc;
import io.reconcile.rpc.server.RpcEndpointConfiguration;
import io.reconcile.tars.TarsEvidenceServer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;

/** 独立服务端适配；enabled=false 时不创建监听器、执行池或注册服务。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "validation.server.ingress.tars.enabled", havingValue = "true")
@Import(RpcEndpointConfiguration.class)
public class TarsEvidenceServerConfiguration {

  /** 容器启动导出，停止释放；host 默认仅监听本机，外部开放由部署显式配置。 */
  @Bean(initMethod = "start", destroyMethod = "close")
  public TarsEvidenceServer tarsEvidenceServer(
      EvidenceRpc endpoint,
      Environment environment,
      @Value("${validation.server.ingress.tars.host:127.0.0.1}") String host,
      @Value("${validation.server.ingress.tars.port:18600}") int port,
      @Value("${validation.server.ingress.tars.alias:Reconcile.Evidence.Service}") String alias)
      throws Exception {
    DiscoveryOptions discovery =
        DiscoveryBindings.read(
            environment, "validation.server.ingress.tars.discovery", TransportProtocol.TARS);
    DiscoveryBindings.validateServer(discovery, TransportProtocol.TARS, host, port);
    return new TarsEvidenceServer(endpoint, host, port, alias, discovery);
  }

  /** 依赖已启动的协议 Server；Spring 销毁顺序确保先摘除注册地址。 */
  @Bean(initMethod = "start", destroyMethod = "close")
  public IngressRegistration tarsRegistration(TarsEvidenceServer server, Environment environment)
      throws Exception {
    String prefix = "validation.server.ingress.tars";
    DiscoveryOptions options =
        DiscoveryBindings.read(environment, prefix + ".discovery", TransportProtocol.TARS);
    return new IngressRegistration(
        options,
        TransportProtocol.TARS,
        environment.getProperty(prefix + ".host", "127.0.0.1"),
        environment.getProperty(prefix + ".port", Integer.class, 18600),
        environment.getProperty(prefix + ".alias", "Reconcile.Evidence.Service"));
  }
}
