package io.reconcile.openfeign;

import io.reconcile.api.transport.EvidenceTransport;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.*;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.annotation.*;

/** 可选客户端装配：只有显式选择 OPENFEIGN 才创建代理；不修改服务端 HTTP 接口。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "validation.transport.type", havingValue = "OPENFEIGN")
@EnableFeignClients(clients = PlatformEvidenceClient.class)
public class OpenFeignTransportAutoConfiguration {
  /** 尊重接入方自行定义的通道，避免产生多个候选 EvidenceTransport。 */
  @Bean
  @ConditionalOnMissingBean(EvidenceTransport.class)
  public EvidenceTransport openFeignEvidenceTransport(
      PlatformEvidenceClient client,
      @Value("${validation.transport.openfeign.token}") String token) {
    return new OpenFeignEvidenceTransport(client, token);
  }
}
