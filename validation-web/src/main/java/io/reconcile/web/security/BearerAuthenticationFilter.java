package io.reconcile.web.security;

import io.reconcile.api.support.Json;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import javax.servlet.*;
import javax.servlet.http.*;
import org.springframework.web.filter.OncePerRequestFilter;

/** 平台/可选远程服务的认证过滤器。限制输入大小，验证令牌后写入可信主体。 */
public final class BearerAuthenticationFilter extends OncePerRequestFilter {
  /** 请求属性名称，认证过滤器写入可信主体，控制器不得信任用户传入同名参数。 */
  public static final String PRINCIPAL = "validation.authenticatedPrincipal";
  /** 认证主体到令牌映射；过滤器反向校验令牌后产生可信 principal。 */
  private final Map<String, String> tokens;
  /** 服务端显式公开的静态 GET 路径；默认空集，远程 worker 的认证行为保持不变。 */
  private final Set<String> publicGetPaths;

  /** 构造BearerAuthenticationFilter，固定所需依赖和运行参数；平台/可选远程服务的认证过滤器。限制输入大小，验证令牌后写入可信主体。 */
  public BearerAuthenticationFilter(Map<String, String> tokens) {
    this(tokens, Collections.emptySet());
  }

  /** 只允许指定路径的静态 GET，路径不接受前缀或通配符，不放开任何动态 API。 */
  public BearerAuthenticationFilter(Map<String, String> tokens, Set<String> publicGetPaths) {
    this.publicGetPaths = new HashSet<>(publicGetPaths);
    this.tokens = new LinkedHashMap<>(tokens);
    if (tokens.isEmpty()
        || tokens.entrySet().stream()
            .anyMatch(
                e ->
                    e.getKey() == null
                        || e.getKey().isEmpty()
                        || e.getValue() == null
                        || e.getValue().length() < 16)
        || new HashSet<>(tokens.values()).size() != tokens.size())
      throw new IllegalArgumentException(
          "Distinct principal tokens of at least 16 characters are required");
  }

  /** 精确白名单只跳过静态 GET；查询参数不能改变目标资源，其他方法仍需认证。 */
  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return "GET".equals(request.getMethod()) && publicGetPaths.contains(request.getServletPath());
  }

  /** 校验令牌、限制请求体并写入可信主体，鉴权失败不进入业务控制器。 */
  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String auth = request.getHeader("Authorization"), principal = null;
    if (auth != null && auth.startsWith("Bearer ")) {
      byte[] supplied = auth.substring(7).getBytes(StandardCharsets.UTF_8);
      for (Map.Entry<String, String> entry : tokens.entrySet()) {
        if (MessageDigest.isEqual(supplied, entry.getValue().getBytes(StandardCharsets.UTF_8)))
          principal = entry.getKey();
      }
    }
    if (principal == null) {
      reject(response, 401, "Authentication required");
      return;
    }
    if (!"POST".equals(request.getMethod())) {
      reject(response, 405, "POST required");
      return;
    }
    ByteArrayOutputStream body = new ByteArrayOutputStream();
    byte[] buffer = new byte[4096];
    int n;
    while ((n = request.getInputStream().read(buffer)) != -1) {
      if (body.size() + n > 2 * 1024 * 1024) {
        reject(response, 413, "Payload too large");
        return;
      }
      body.write(buffer, 0, n);
    }
    request.setAttribute(PRINCIPAL, principal);
    final byte[] bytes = body.toByteArray();
    chain.doFilter(
        new HttpServletRequestWrapper(request) {
          /** 获取inputStream 属性。 */
          @Override
          public ServletInputStream getInputStream() {
            ByteArrayInputStream input = new ByteArrayInputStream(bytes);
            return new ServletInputStream() {
              /** 解析严格 JSON 或读取缓存请求体；无效内容拒绝，避免类型/尾随内容歧义。 */
              public int read() {
                return input.read();
              }

              /** 报告缓存流是否已读取完毕。 */
              public boolean isFinished() {
                return input.available() == 0;
              }

              /** 报告缓存流当前可读状态，本实现为内存同步流。 */
              public boolean isReady() {
                return true;
              }

              /** 配置readListener 属性。 */
              public void setReadListener(ReadListener listener) {
                throw new UnsupportedOperationException("Synchronous RPC only");
              }
            };
          }

          /** 获取reader 属性。 */
          @Override
          public BufferedReader getReader() {
            return new BufferedReader(
                new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
          }
        },
        response);
  }

  /** 输出统一拒绝响应，不泄露凭据或内部异常堆栈。 */
  private void reject(HttpServletResponse response, int status, String message) throws IOException {
    response.setStatus(status);
    response.setContentType("application/json;charset=UTF-8");
    response.getWriter().write(Json.write(Collections.singletonMap("error", message)));
  }
}
