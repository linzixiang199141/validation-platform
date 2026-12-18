package io.reconcile;

import static org.junit.Assert.*;

import io.reconcile.api.http.HttpJsonClient;
import io.reconcile.api.model.Models.*;
import io.reconcile.examples.PlatformSingleRulesExample;
import io.reconcile.server.ServerApplication;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;

/** 真实 Boot 随机端口验证过滤器顺序、监控专用令牌以及多租户手工 Worker 的共享埋点。 */
public class MonitoringHttpTest {
  /** 仅用于测试的监控凭据，不复用管理员令牌。 */
  private static final String MONITOR = "monitoring-only-http-test-0123456789";
  /** 完成请求并关闭连接；401/405 等拒绝也校验状态码。 */
  private String request(String base, String path, String method, String token, int status)
      throws Exception {
    HttpURLConnection connection = (HttpURLConnection) new URL(base + path).openConnection();
    connection.setConnectTimeout(2000);
    connection.setReadTimeout(5000);
    connection.setRequestMethod(method);
    if (token != null) connection.setRequestProperty("Authorization", "Bearer " + token);
    try {
      assertEquals(status, connection.getResponseCode());
      if (status != 200) return "";
      try (InputStream in = connection.getInputStream();
          ByteArrayOutputStream out = new ByteArrayOutputStream()) {
        byte[] data = new byte[4096];
        int count;
        while ((count = in.read(data)) != -1) out.write(data, 0, count);
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
      }
    } finally {
      connection.disconnect();
    }
  }
  /** 平台端点只接受独立监控令牌，不能用它发布场景；租户未配置监控身份仍可抓取运行指标。 */
  @Test
  public void tenantServerUsesSharedMetricsWithoutBypassingBusinessAuthentication()
      throws Exception {
    String prefix = "--validation.server.tenancy.tenants.alpha.";
    try (ServletWebServerApplicationContext context =
        (ServletWebServerApplicationContext)
            new SpringApplicationBuilder(ServerApplication.class)
                .run(
                    "--server.port=0",
                    "--server.address=127.0.0.1",
                    "--spring.main.banner-mode=off",
                    "--validation.server.tenancy.enabled=true",
                    prefix + "jdbc-url=jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1",
                    prefix + "db-user=sa",
                    prefix + "schema=/schema.sql",
                    prefix + "initialize-schema=true",
                    prefix + "principals.alpha-admin=admin",
                    prefix + "principals.alpha-source=trade-source",
                    "--validation.server.tokens.alpha-admin=alpha-admin-token-test",
                    "--validation.server.tokens.alpha-source=alpha-source-token-test",
                    "--validation.server.monitoring.enabled=true",
                    "--validation.server.monitoring.token=" + MONITOR)) {
      String base = "http://127.0.0.1:" + context.getWebServer().getPort();
      request(base, "/internal/prometheus", "GET", null, 401);
      request(base, "/internal/prometheus", "GET", "alpha-admin-token-test", 401);
      request(base, "/internal/prometheus", "POST", MONITOR, 405);
      request(base, "/scenes", "POST", MONITOR, 401);
      request(base, "/metrics", "GET", "alpha-admin-token-test", 405);
      new HttpJsonClient(base, "alpha-admin-token-test", 5000)
          .post("/scenes", PlatformSingleRulesExample.platformPlan(), Receipt.class);
      io.reconcile.server.tenant.TenantResources resources =
          context.getBean(io.reconcile.server.tenant.TenantResources.class);
      assertSame(
          context.getBean(io.reconcile.server.monitoring.PlatformMetrics.class),
          resources.service("alpha").operationalMetrics());
      String scrape = request(base, "/internal/prometheus", "GET", MONITOR, 200);
      assertTrue(scrape.contains("reconcile_platform_operations_total"));
      assertTrue(scrape.contains("tenant=\"alpha\""));
      assertFalse(scrape.contains("alpha-admin-token-test"));
    }
  }
}
