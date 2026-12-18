package io.reconcile.server.monitoring;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import javax.servlet.*;
import javax.servlet.http.*;
import org.springframework.web.filter.OncePerRequestFilter;

/** 独立监控入口。精确匹配路径，认证后直接返回内存指标，不进入业务认证、租户限流或数据库。 */
public final class PrometheusMetricsFilter extends OncePerRequestFilter {
  /** 固定只读端点；不使用前缀匹配或放开其他内部路径。 */
  public static final String PATH = "/internal/prometheus";
  /** 进程指标注册表。 */
  private final PlatformMetrics metrics;
  /** 监控专用令牌的 UTF-8 快照，启用时非空。 */
  private final byte[] token;
  /** 普通 Spring MVC 可通过 DelegatingFilterProxy 装配同一过滤器。 */
  public PrometheusMetricsFilter(PlatformMetrics metrics, String token) {
    this.metrics = java.util.Objects.requireNonNull(metrics, "metrics");
    if (metrics.prometheusEnabled()
        && (token == null || token.length() < 32 || token.trim().length() != token.length()))
      throw new IllegalArgumentException(
          "Monitoring requires a dedicated token of at least 32 characters");
    this.token = token == null ? new byte[0] : token.getBytes(StandardCharsets.UTF_8);
  }
  /** 其他路径全部沿用既有业务认证，不使用监控令牌放行。 */
  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return !PATH.equals(request.getServletPath());
  }
  /** 禁用返回 404；启用后仅 GET 携带正确 Bearer 凭据才可读取。 */
  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    response.setHeader("Cache-Control", "no-store");
    if (!metrics.prometheusEnabled()) {
      response.setStatus(404);
      return;
    }
    if (!"GET".equals(request.getMethod())) {
      response.setHeader("Allow", "GET");
      response.setStatus(405);
      return;
    }
    String supplied = request.getHeader("Authorization");
    if (supplied == null
        || !supplied.startsWith("Bearer ")
        || supplied.length() > 4096
        || !MessageDigest.isEqual(token, supplied.substring(7).getBytes(StandardCharsets.UTF_8))) {
      response.setHeader("WWW-Authenticate", "Bearer");
      response.setStatus(401);
      return;
    }
    response.setContentType("text/plain;version=0.0.4;charset=UTF-8");
    response.getWriter().write(metrics.scrape());
  }
}
