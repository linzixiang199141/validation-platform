package io.reconcile.rpc.server;

import io.reconcile.rpc.*;
import io.reconcile.server.service.ValidationService;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.*;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.*;

/** 各可选协议共用业务入口，协议模块只负责传输，不复制对账逻辑。 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(RpcEndpointConfiguration.Security.class)
public class RpcEndpointConfiguration {
  /** RPC 签名凭据与 HTTP 令牌独立管理。 */
  @ConfigurationProperties(prefix = "validation.server.rpc")
  public static class Security {
    /** 认证主体对应签名密钥，部署时从密钥配置注入。 */
    private Map<String, String> secrets = new LinkedHashMap<>();
    /** 返回凭据配置，不得输出到日志。 */
    public Map<String, String> getSecrets() {
      return secrets;
    }
    /** Spring 绑定部署密钥。 */
    public void setSecrets(Map<String, String> value) {
      secrets = value;
    }
  }
  /** 默认单租户入口；多租户模块可提供相同契约并完成身份授权及路由。 */
  @Bean
  @ConditionalOnMissingBean(EvidenceRpc.class)
  public EvidenceRpc platformEvidenceRpc(
      Security security,
      ValidationService service,
      org.springframework.beans.factory.ObjectProvider<io.reconcile.server.tenant.TenantRegistry>
          tenants) {
    return new AuthenticatedEvidenceEndpoint(
        security.getSecrets(),
        (principal, event) -> {
          io.reconcile.server.tenant.TenantRegistry registry = tenants.getIfAvailable();
          if (registry == null) return service.submitEvidence(principal, event);
          io.reconcile.server.tenant.TenantRegistry.Grant grant = registry.resolve(principal);
          registry.verify(grant, event.tenantId);
          registry.verifyApp(grant.tenantId, event.appId);
          try (io.reconcile.server.tenant.TenantRegistry.Permit permit = registry.enter(grant)) {
            return service.submitEvidence(grant.principal, event);
          }
        });
  }
}
