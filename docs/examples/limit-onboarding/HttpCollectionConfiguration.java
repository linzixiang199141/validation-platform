package example.onboarding;

import io.reconcile.api.http.HttpJsonClient;
import io.reconcile.api.transport.EvidenceTransport;
import io.reconcile.sdk.transport.HttpEvidenceTransport;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 使用方的 HTTP 采集通道配置，由普通 Spring 或 Boot 主容器导入。 */
@Configuration
public class HttpCollectionConfiguration {
  /** 当前应用独立令牌由环境注入；1000ms 为连接、读取各自的超时参数。 */
  @Bean
  public EvidenceTransport evidenceTransport(
      @Value("${RECONCILE_PLATFORM_URL}") String baseUrl,
      @Value("${RECONCILE_APP_TOKEN}") String appToken) {
    return new HttpEvidenceTransport(new HttpJsonClient(baseUrl, appToken, 1000), "/evidence");
  }
}
