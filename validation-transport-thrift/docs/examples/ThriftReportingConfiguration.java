package example.reporting;

import io.reconcile.api.transport.EvidenceTransport;
import io.reconcile.discovery.TransportProtocol;
import io.reconcile.discovery.spring.DiscoveryBindings;
import io.reconcile.rpc.RpcEvidenceTransport;
import io.reconcile.rpc.discovery.ManagedEvidenceRpc;
import io.reconcile.rpc.discovery.RpcClientOptions;
import io.reconcile.rpc.discovery.RpcClients;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/** 业务应用的 Thrift 上报配置；由普通 Spring 5 或 Boot 2 导入。 */
@Configuration
public class ThriftReportingConfiguration {
    /** 建立直连或注册发现客户端；随容器关闭释放目录与网络资源。 */
    @Bean(destroyMethod = "close")
    public ManagedEvidenceRpc evidenceRpc(Environment env) throws Exception {
        RpcClientOptions options = new RpcClientOptions();
        options.setAddress(env.getProperty("report.address"));
        options.setAlias(env.getProperty("report.alias", "Reconcile.Evidence.Service"));
        options.setTimeoutMs(env.getProperty("report.timeout-ms", Integer.class, 3000));
        options.setDiscovery(DiscoveryBindings.read(
            env, "report.discovery", TransportProtocol.THRIFT));
        return RpcClients.connect(TransportProtocol.THRIFT, options);
    }

    /** 固定认证主体与密钥；统一包装签名、调用及回执校验。 */
    @Bean
    public EvidenceTransport evidenceTransport(
            ManagedEvidenceRpc client,
            @Value("${report.principal}") String principal,
            @Value("${report.secret}") String secret) {
        return new RpcEvidenceTransport(client, principal, secret);
    }
}
