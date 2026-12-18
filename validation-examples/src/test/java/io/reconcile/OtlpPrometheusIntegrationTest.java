package io.reconcile;

import static org.junit.Assert.*;

import com.fasterxml.jackson.databind.JsonNode;
import io.reconcile.api.support.Json;
import io.reconcile.server.monitoring.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.*;

/** 可选真实 Prometheus 验收；仅在指定 prometheus.binary 时运行，使用临时存储和回环随机端口。 */
public class OtlpPrometheusIntegrationTest {
  /** 创建独立指标进程身份，使用一秒推送周期。 */
  private PlatformMetrics metrics(int port, String instance) {
    MonitoringProperties p = new MonitoringProperties();
    p.setEnabled(true);
    p.setBackends(Collections.singletonList("OTLP"));
    p.getPush().setEndpoint("http://127.0.0.1:" + port + "/api/v1/otlp/v1/metrics");
    p.getPush().setInstanceId(instance);
    p.getPush().setInterval(java.time.Duration.ofSeconds(1));
    p.getPush().setTimeout(java.time.Duration.ofMillis(500));
    return new PlatformMonitoringConfiguration().platformMetrics(p);
  }
  /** 使用有限 HTTP 超时读取 Prometheus JSON 查询结果。 */
  private JsonNode query(int port, String expression) throws Exception {
    HttpURLConnection c =
        (HttpURLConnection)
            new URL(
                    "http://127.0.0.1:"
                        + port
                        + "/api/v1/query?query="
                        + URLEncoder.encode(expression, "UTF-8"))
                .openConnection();
    c.setConnectTimeout(500);
    c.setReadTimeout(1000);
    try (InputStream input = c.getInputStream();
        ByteArrayOutputStream output = new ByteArrayOutputStream()) {
      byte[] bytes = new byte[4096];
      int n;
      while ((n = input.read(bytes)) >= 0) output.write(bytes, 0, n);
      JsonNode result =
          Json.read(new String(output.toByteArray(), StandardCharsets.UTF_8), JsonNode.class);
      assertEquals("success", result.path("status").asText());
      return result.path("data").path("result");
    } finally {
      c.disconnect();
    }
  }
  /** 等待异步入库并检查唯一序列值，失败时返回最后的查询上下文。 */
  private void awaitValue(int port, String expression, double expected) throws Exception {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
    JsonNode result = null;
    while (System.nanoTime() < end) {
      try {
        result = query(port, expression);
        if (result.size() == 1
            && Math.abs(result.get(0).path("value").get(1).asDouble() - expected) < .0001) return;
      } catch (IOException startup) {
        /* 本机进程尚未就绪时继续短间隔检查。 */
      }
      Thread.sleep(100);
    }
    fail("Query did not reach " + expected + ": " + expression + " => " + result);
  }
  /** 两个实例真实写入，验证 job/instance、Counter 名称及 Histogram 秒单位和经典桶。 */
  @Test
  public void pushMetricsAreQueryableByExistingDashboardNames() throws Exception {
    String binary = System.getProperty("prometheus.binary");
    Assume.assumeTrue("Set -Dprometheus.binary for real local integration", binary != null);
    int port;
    try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
      port = socket.getLocalPort();
    }
    Path dir = Files.createTempDirectory("reconcile-prometheus-otlp-");
    Path config = dir.resolve("prometheus.yml");
    Files.write(
        config,
        ("global:\n  evaluation_interval: 1s\notlp:\n  translation_strategy: UnderscoreEscapingWithSuffixes\n")
            .getBytes(StandardCharsets.UTF_8));
    Process process =
        new ProcessBuilder(
                binary,
                "--config.file=" + config,
                "--web.enable-otlp-receiver",
                "--web.listen-address=127.0.0.1:" + port,
                "--storage.tsdb.path=" + dir.resolve("data"))
            .redirectErrorStream(true)
            .redirectOutput(dir.resolve("prometheus.log").toFile())
            .start();
    try (PlatformMetrics first = metrics(port, "integration-node-1");
        PlatformMetrics second = metrics(port, "integration-node-2")) {
      for (int i = 0; i < 3; i++) first.measure(PlatformMetrics.Operation.EVIDENCE, () -> "ok");
      for (int i = 0; i < 5; i++) second.measure(PlatformMetrics.Operation.EVIDENCE, () -> "ok");
      String selector =
          "{job=\"reconcile-platform\",monitoring_transport=\"PUSH\",operation=\"EVIDENCE\",outcome=\"SUCCESS\"}";
      awaitValue(port, "sum(reconcile_platform_operations_total" + selector + ")", 8);
      awaitValue(port, "count(reconcile_platform_operations_total" + selector + ")", 2);
      awaitValue(
          port,
          "reconcile_platform_operations_total"
              + selector.replace("}", ",instance=\"integration-node-1\"}"),
          3);
      awaitValue(
          port,
          "sum(reconcile_platform_operation_duration_seconds_count{job=\"reconcile-platform\",monitoring_transport=\"PUSH\",operation=\"EVIDENCE\"})",
          8);
      awaitValue(
          port,
          "sum(reconcile_platform_operation_duration_seconds_bucket{job=\"reconcile-platform\",monitoring_transport=\"PUSH\",operation=\"EVIDENCE\",le=\"+Inf\"})",
          8);
      awaitValue(
          port,
          "count(reconcile_platform_monitoring_heartbeat{job=\"reconcile-platform\",monitoring_transport=\"PUSH\"})",
          2);
      assertEquals(
          0,
          query(port, "reconcile_platform_operations_total{monitoring_transport=\"PULL\"}").size());
    } finally {
      process.destroy();
      if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroyForcibly();
    }
  }
}
