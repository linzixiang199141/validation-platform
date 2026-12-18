package io.reconcile.server.tenant;

import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.support.Json;
import io.reconcile.web.security.BearerAuthenticationFilter;
import java.io.IOException;
import java.util.Collections;
import javax.servlet.*;
import javax.servlet.http.*;
import org.springframework.web.filter.OncePerRequestFilter;

/** 在已有 HTTP 身份验证后建立租户作用域，覆盖管理 API、结果查询与上报。 */
public final class TenantAuthenticationFilter extends OncePerRequestFilter {
  /** 可信身份关系。 */
  private final TenantRegistry registry;
  /** 注入授权注册表。 */
  public TenantAuthenticationFilter(TenantRegistry registry) {
    this.registry = registry;
  }
  /** 静态公开资源没有认证主体，无需租户数据库。 */
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return request.getAttribute(BearerAuthenticationFilter.PRINCIPAL) == null;
  }
  /** 切换为租户内部身份，admin 只在其租户物理库内生效。 */
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String external = (String) request.getAttribute(BearerAuthenticationFilter.PRINCIPAL);
    try {
      TenantRegistry.Grant grant = registry.resolve(external);
      registry.verify(grant, request.getHeader("X-Reconcile-Tenant"));
      try (TenantRegistry.Permit permit = registry.enter(grant)) {
        request.setAttribute(BearerAuthenticationFilter.PRINCIPAL, grant.principal);
        chain.doFilter(request, response);
      } finally {
        request.setAttribute(BearerAuthenticationFilter.PRINCIPAL, external);
      }
    } catch (ProtocolException e) {
      response.setStatus(e.status);
      response.setContentType("application/json;charset=UTF-8");
      response.getWriter().write(Json.write(Collections.singletonMap("error", e.getMessage())));
    }
  }
}
