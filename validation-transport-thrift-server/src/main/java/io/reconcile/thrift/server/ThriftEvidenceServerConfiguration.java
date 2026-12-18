package io.reconcile.thrift.server;

import io.reconcile.discovery.*;
import io.reconcile.discovery.spring.*;
import io.reconcile.rpc.EvidenceRpc;
import io.reconcile.rpc.server.RpcEndpointConfiguration;
import io.reconcile.thrift.ThriftEvidenceServer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;

/** 独立服务端适配；enabled=false 时不创建监听器、执行池或注册服务。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "validation.server.ingress.thrift.enabled", havingValue = "true")
@Import(RpcEndpointConfiguration.class)
public class ThriftEvidenceServerConfiguration {

  /** 容器启动导出，停止释放；host 默认仅监听本机，外部开放由部署显式配置。 */
  @Bean(initMethod = "start", destroyMethod = "close")
  public ThriftEvidenceServer thriftEvidenceServer(
      EvidenceRpc endpoint,
      Environment environment,
      @Value("${validation.server.ingress.thrift.host:127.0.0.1}") String host,
      @Value("${validation.server.ingress.thrift.port:9092}") int port,
      @Value("${validation.server.ingress.thrift.alias:Reconcile.Evidence.Service}") String alias)
      throws Exception {
    DiscoveryOptions discovery =
        DiscoveryBindings.read(
            environment, "validation.server.ingress.thrift.discovery", TransportProtocol.THRIFT);
    DiscoveryBindings.validateServer(discovery, TransportProtocol.THRIFT, host, port);
    return new ThriftEvidenceServer(endpoint, host, port);
  }

  /** 依赖已启动的协议 Server；Spring 销毁顺序确保先摘除注册地址。 */
  @Bean(initMethod = "start", destroyMethod = "close")
  public IngressRegistration thriftRegistration(
      ThriftEvidenceServer server, Environment environment) throws Exception {
    String prefix = "validation.server.ingress.thrift";
    DiscoveryOptions options =
        DiscoveryBindings.read(environment, prefix + ".discovery", TransportProtocol.THRIFT);
    return new IngressRegistration(
        options,
        TransportProtocol.THRIFT,
        environment.getProperty(prefix + ".host", "127.0.0.1"),
        environment.getProperty(prefix + ".port", Integer.class, 9092),
        environment.getProperty(prefix + ".alias", "Reconcile.Evidence.Service"));
  }
}
