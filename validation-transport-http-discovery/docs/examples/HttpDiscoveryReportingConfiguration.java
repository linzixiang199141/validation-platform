package example.reporting;

import io.reconcile.discovery.TransportProtocol;
import io.reconcile.discovery.spring.DiscoveryBindings;
import io.reconcile.http.discovery.DiscoveryHttpEvidenceTransport;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/** 原生 HTTP 的注册发现通道，适用于普通 Spring 5 / Boot 2。 */
@Configuration
public class HttpDiscoveryReportingConfiguration {
    /** 关闭时释放地址刷新线程及注册客户端。 */
    @Bean(destroyMethod = "close")
    public DiscoveryHttpEvidenceTransport evidenceTransport(Environment env) throws Exception {
        return new DiscoveryHttpEvidenceTransport(
            DiscoveryBindings.read(env, "report.discovery", TransportProtocol.HTTP),
            env.getRequiredProperty("report.token"),
            env.getProperty("report.timeout-ms", Integer.class, 3000));
    }
}
