package io.reconcile.server.gateway;

import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.transport.ValidationGateway;
import io.reconcile.server.service.ValidationService;
import java.util.function.Supplier;

/** 可由 协议网关 导出的平台实现；部署层提供可信认证主体解析器，不信任请求中的 appId。 */
public final class PlatformGateway implements ValidationGateway {
  /** 统一事务、权限和状态管理服务。 */
  private final ValidationService service;
  /** 从 网关已认证请求上下文读取主体；测试可注入固定身份，生产不得直接信任附件字符串。 */
  private final Supplier<String> authenticatedPrincipal;
  /** 注入已认证主体解析与平台服务，不直接创建或启动 HTTP 注册中心连接。 */
  public PlatformGateway(ValidationService service, Supplier<String> authenticatedPrincipal) {
    this.service = service;
    this.authenticatedPrincipal = authenticatedPrincipal;
  }
  /** 读取可信主体，未认证请求拒绝。 */
  private String principal() {
    String p = authenticatedPrincipal.get();
    if (p == null || p.isEmpty()) throw new ProtocolException(401, "Authentication required");
    return p;
  }
  /** 平台持久化后返回 ACCEPTED/DUPLICATE，规则异步执行。 */
  public Receipt submitEvidence(EvidenceEvent event) {
    return service.submitEvidence(principal(), event);
  }
  /** 可选远程规则返回结果的接口，普通采集方无需调用。 */
  public Receipt reportValidation(ValidationReport report) {
    return service.reportValidation(principal(), report);
  }
  /** 查询已经授权的实例，不能跨租户任意读取。 */
  public CaseView queryCase(String caseId) {
    return service.queryCase(principal(), caseId);
  }
}
