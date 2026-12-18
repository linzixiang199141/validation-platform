package io.reconcile;

import static org.junit.Assert.*;

import io.reconcile.server.monitoring.*;
import java.util.*;
import org.junit.Test;
import org.springframework.boot.context.properties.bind.*;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.mock.web.*;

/** 验证 Spring 配置、SPI 动态发现及纯推送/双通道抓取鉴权；发送目标仅为测试回环端口。 */
public class MonitoringPushTest {
  /** 使用真实 Spring Binder 处理时长、认证头及后端列表。 */
  private MonitoringProperties properties(String backends) {
    Map<String, Object> values = new HashMap<>();
    values.put("validation.server.monitoring.enabled", true);
    values.put("validation.server.monitoring.backends", backends);
    values.put("validation.server.monitoring.push.endpoint", "http://127.0.0.1:1/v1/metrics");
    values.put("validation.server.monitoring.push.instance-id", "test-node");
    values.put("validation.server.monitoring.push.interval", "30s");
    values.put("validation.server.monitoring.push.timeout", "100ms");
    values.put("validation.server.monitoring.push.headers.Authorization", "Bearer push-secret");
    return new Binder(new MapConfigurationPropertySource(values))
        .bind("validation.server.monitoring", Bindable.of(MonitoringProperties.class))
        .get();
  }
  /** 纯推送不要求抓取令牌，专用抓取入口返回404。 */
  @Test
  public void pushOnlyUsesBoundOptionsAndDoesNotOpenScrape() throws Exception {
    MonitoringProperties p = properties("OTLP");
    assertEquals("PT30S", p.getPush().toOptions().get("interval"));
    assertEquals("Bearer push-secret", p.getPush().getHeaders().get("Authorization"));
    try (PlatformMetrics metrics = new PlatformMonitoringConfiguration().platformMetrics(p)) {
      assertTrue(metrics.enabled());
      assertFalse(metrics.prometheusEnabled());
      PrometheusMetricsFilter filter = new PrometheusMetricsFilter(metrics, null);
      MockHttpServletRequest request =
          new MockHttpServletRequest("GET", PrometheusMetricsFilter.PATH);
      request.setServletPath(PrometheusMetricsFilter.PATH);
      MockHttpServletResponse response = new MockHttpServletResponse();
      filter.doFilter(request, response, new MockFilterChain());
      assertEquals(404, response.getStatus());
    }
  }
  /** 双通道同时开启，抓取仍要求独立令牌且同一调用只计一次。 */
  @Test
  public void bothBackendsRetainPullBehavior() {
    MonitoringProperties p = properties("PROMETHEUS,OTLP,OTLP");
    try (PlatformMetrics metrics = new PlatformMonitoringConfiguration().platformMetrics(p)) {
      assertTrue(metrics.prometheusEnabled());
      assertThrows(
          IllegalArgumentException.class, () -> new PrometheusMetricsFilter(metrics, null));
      metrics.measure(PlatformMetrics.Operation.EVIDENCE, () -> "ok");
      assertEquals(
          1,
          PlatformMonitoringTest.value(
              metrics,
              "reconcile_platform_operations_total",
              "operation=\"EVIDENCE\"",
              "outcome=\"SUCCESS\"",
              "monitoring_transport=\"PULL\""),
          0);
      assertTrue(metrics.scrape().contains("reconcile_platform_monitoring_heartbeat"));
    }
  }
  /** 总开关关闭时不要求推送地址；启用且缺少身份时明确失败。 */
  @Test
  public void disabledSkipsPushValidationAndEnabledFailsForMissingIdentity() {
    MonitoringProperties p = new MonitoringProperties();
    p.setBackends(Collections.singletonList("OTLP"));
    try (PlatformMetrics metrics = new PlatformMonitoringConfiguration().platformMetrics(p)) {
      assertFalse(metrics.enabled());
    }
    p.setEnabled(true);
    assertThrows(
        IllegalArgumentException.class,
        () -> new PlatformMonitoringConfiguration().platformMetrics(p));
  }
}
