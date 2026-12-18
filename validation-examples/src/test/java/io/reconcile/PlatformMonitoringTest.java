package io.reconcile;

import static org.junit.Assert.*;

import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.model.ObservabilityModels.Query;
import io.reconcile.api.security.TenantContext;
import io.reconcile.api.support.Json;
import io.reconcile.remotecompat.LimitExample;
import io.reconcile.server.monitoring.*;
import io.reconcile.server.service.ObservabilityService;
import io.reconcile.server.tenant.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import org.springframework.mock.web.*;

/** 隔离 H2 与真实事务验证：并发幂等、提交后计数、查询失败、限流以及监控认证不改变业务行为。 */
public class PlatformMonitoringTest {
  /** 提取指定指标的数值，标签顺序不影响断言。 */
  static double value(PlatformMetrics metrics, String name, String... labels) {
    for (String line : metrics.scrape().split("\n")) {
      if (!line.startsWith(name + "{") && !line.startsWith(name + " ")) continue;
      boolean match = true;
      for (String label : labels) match &= line.contains(label);
      if (match) return Double.parseDouble(line.substring(line.lastIndexOf(' ') + 1));
    }
    throw new AssertionError("Missing metric: " + name + Arrays.toString(labels));
  }
  /** 每次测试创建新数据库与服务，只有内存数据被修改。 */
  private PlatformTest platform(PlatformMetrics metrics) {
    PlatformTest p = new PlatformTest();
    p.setup();
    p.service.setOperationalMetrics(metrics);
    p.plan();
    return p;
  }

  /** 同一消息并发重投只接受一次、只创建一次任务和 WAIT 流水。 */
  @Test
  public void concurrentDuplicatesAndConflictKeepOneCommittedResult() throws Exception {
    try (PlatformMetrics metrics = new PlatformMetrics(true)) {
      PlatformTest p = platform(metrics);
      EvidenceEvent event = LimitExample.evidence("private-business-key", "PASS");
      ExecutorService pool = Executors.newFixedThreadPool(8);
      try {
        List<Future<Receipt>> futures = new ArrayList<>();
        for (int i = 0; i < 16; i++)
          futures.add(pool.submit(() -> p.service.submitEvidence(event.appId, event)));
        int accepted = 0;
        String id = null;
        for (Future<Receipt> future : futures) {
          Receipt receipt = future.get(20, TimeUnit.SECONDS);
          if ("ACCEPTED".equals(receipt.status)) accepted++;
          id = receipt.id;
        }
        assertEquals(1, accepted);
        assertEquals(2, p.service.queryCase(event.appId, id).tasks.size());
      } finally {
        pool.shutdownNow();
      }
      assertEquals(
          1,
          value(
              metrics,
              "reconcile_platform_operations_total",
              "operation=\"EVIDENCE\"",
              "outcome=\"SUCCESS\""),
          0);
      assertEquals(
          15,
          value(
              metrics,
              "reconcile_platform_operations_total",
              "operation=\"EVIDENCE\"",
              "outcome=\"DUPLICATE\""),
          0);
      assertEquals(
          1, value(metrics, "reconcile_platform_result_changes_total", "status=\"WAIT\""), 0);
      event.result = Json.tree(Collections.singletonMap("decision", "REJECT"));
      p.rejects(409, () -> p.service.submitEvidence(event.appId, event));
      assertEquals(
          1,
          value(
              metrics,
              "reconcile_platform_operations_total",
              "operation=\"EVIDENCE\"",
              "outcome=\"CONFLICT\""),
          0);
      assertEquals(0, value(metrics, "reconcile_platform_inflight", "operation=\"EVIDENCE\""), 0);
      assertFalse(metrics.scrape().contains("private-business-key"));
      assertFalse(metrics.scrape().contains(event.eventId));
    }
  }

  /** H2 故障注入：结果流水已经插入但实例保存失败，整个事务必须回滚。 */
  public static class RejectCaseUpdate implements org.h2.api.Trigger {
    /** 不保存连接或数据库状态。 */
    public void init(
        Connection c, String schema, String name, String table, boolean before, int type) {}
    /** 在最终状态写入点强制失败，覆盖事务提交回调的正确性。 */
    public void fire(Connection c, Object[] oldRow, Object[] newRow) throws SQLException {
      throw new SQLException("Injected rollback", "45000");
    }
    /** 无额外资源。 */
    public void close() {}
    /** 移除触发器无需清理。 */
    public void remove() {}
  }

  /** 回滚不能增加结果指标；失败后使用原 eventId 重试仍可正常接受。 */
  @Test
  public void rolledBackOutcomeDoesNotIncrementMetrics() {
    try (PlatformMetrics metrics = new PlatformMetrics(true)) {
      PlatformTest p = platform(metrics);
      p.db.tx(
          c -> {
            try (Statement s = c.createStatement()) {
              s.execute(
                  "CREATE TRIGGER reject_update BEFORE UPDATE ON validation_case FOR EACH ROW CALL 'io.reconcile.PlatformMonitoringTest$RejectCaseUpdate'");
            }
            return null;
          });
      EvidenceEvent event = LimitExample.evidence("rollback", "PASS");
      try {
        p.service.submitEvidence(event.appId, event);
        fail("expected rollback");
      } catch (RuntimeException expected) {
      }
      assertEquals(
          0, value(metrics, "reconcile_platform_result_changes_total", "status=\"WAIT\""), 0);
      assertEquals(Long.valueOf(0), p.service.metrics().get("validation_case"));
      p.db.tx(
          c -> {
            try (Statement s = c.createStatement()) {
              s.execute("DROP TRIGGER reject_update");
            }
            return null;
          });
      assertEquals("ACCEPTED", p.service.submitEvidence(event.appId, event).status);
      assertEquals(
          1, value(metrics, "reconcile_platform_result_changes_total", "status=\"WAIT\""), 0);
      assertEquals(
          1,
          value(
              metrics,
              "reconcile_platform_operations_total",
              "operation=\"EVIDENCE\"",
              "outcome=\"ERROR\""),
          0);
    }
  }

  /** 相同报告重投不再次发布结果变更；冲突报告保留原始状态。 */
  @Test
  public void duplicateReportsDoNotDoubleCountTransitions() {
    try (PlatformMetrics metrics = new PlatformMetrics(true)) {
      PlatformTest p = platform(metrics);
      CaseView cv = p.submit("PASS");
      for (TaskState task : cv.tasks.values()) {
        ValidationReport report = p.report(task.task, CheckStatus.PASS);
        p.service.reportValidation(task.task.principal, report);
        assertEquals("DUPLICATE", p.service.reportValidation(task.task.principal, report).status);
        report.checks.get(0).status = CheckStatus.FAIL;
        p.rejects(409, () -> p.service.reportValidation(task.task.principal, report));
      }
      assertEquals(
          1, value(metrics, "reconcile_platform_result_changes_total", "status=\"PASS\""), 0);
      assertEquals(
          2,
          value(
              metrics,
              "reconcile_platform_operations_total",
              "operation=\"REPORT\"",
              "outcome=\"DUPLICATE\""),
          0);
    }
  }

  /** 查询埋点覆盖参数失败且不泄露业务条件，失败不留下并发计数。 */
  @Test
  public void queryErrorsAreVisibleAndReleaseInflight() {
    try (PlatformMetrics metrics = new PlatformMetrics(true)) {
      PlatformTest p = platform(metrics);
      ObservabilityService service = new ObservabilityService(p.db, p.service);
      p.rejects(422, () -> service.overview("admin", new Query()));
      assertEquals(
          1,
          value(
              metrics,
              "reconcile_platform_operations_total",
              "operation=\"RESULT_ANALYSIS\"",
              "outcome=\"REJECTED\""),
          0);
      assertEquals(
          0, value(metrics, "reconcile_platform_inflight", "operation=\"RESULT_ANALYSIS\""), 0);
      assertTrue(metrics.scrape().contains("reconcile_platform_operation_duration_seconds_bucket"));
    }
  }

  /** 一个租户占满并发时另一个租户仍可进入；配额释放恢复上下文。 */
  @Test
  public void tenantOverloadDoesNotBlockOtherTenant() {
    try (PlatformMetrics metrics = new PlatformMetrics(true)) {
      Map<String, TenantDefinition> definitions = new LinkedHashMap<>();
      for (String id : Arrays.asList("alpha", "beta")) {
        TenantDefinition d = new TenantDefinition();
        d.setMaxConcurrent(1);
        d.setIngestQps(1000);
        d.getPrincipals().put(id + "-source", "source");
        definitions.put(id, d);
      }
      TenantRegistry registry = new TenantRegistry(definitions, metrics);
      TenantRegistry.Grant alpha = registry.resolve("alpha-source");
      try (TenantRegistry.Permit first = registry.enter(alpha)) {
        try {
          registry.enter(alpha);
          fail("expected limit");
        } catch (ProtocolException ex) {
          assertEquals(429, ex.status);
        }
        try (TenantRegistry.Permit second = registry.enter(registry.resolve("beta-source"))) {
          assertEquals("beta", TenantContext.current());
        }
        assertEquals("alpha", TenantContext.current());
      }
      assertNull(TenantContext.current());
      assertEquals(
          1, value(metrics, "reconcile_platform_tenant_rejections_total", "tenant=\"alpha\""), 0);
      assertEquals(
          0, value(metrics, "reconcile_platform_tenant_rejections_total", "tenant=\"beta\""), 0);
      metrics.tenantRejected("untrusted-business-value");
      assertFalse(metrics.scrape().contains("untrusted-business-value"));
    }
  }

  /** 专用端点认证通过后不进入下游过滤器，不需要任何数据库连接。 */
  @Test
  public void scrapeIsAuthenticatedExactAndDatabaseIndependent() throws Exception {
    String secret = "monitoring-only-test-token-0123456789";
    try (PlatformMetrics metrics = new PlatformMetrics(true)) {
      PrometheusMetricsFilter filter = new PrometheusMetricsFilter(metrics, secret);
      AtomicInteger downstream = new AtomicInteger();
      for (String auth : Arrays.asList("", "Bearer wrong", "Bearer " + secret)) {
        MockHttpServletRequest request =
            new MockHttpServletRequest("GET", PrometheusMetricsFilter.PATH);
        request.setServletPath(PrometheusMetricsFilter.PATH);
        request.addHeader("Authorization", auth);
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, (a, b) -> downstream.incrementAndGet());
        assertEquals(auth.endsWith(secret) ? 200 : 401, response.getStatus());
        if (response.getStatus() == 200)
          assertTrue(
              response
                  .getContentAsString()
                  .contains("# TYPE reconcile_platform_operations_total counter"));
      }
      assertEquals(0, downstream.get());
      MockHttpServletRequest other =
          new MockHttpServletRequest("GET", "/internal/prometheus/extra");
      other.setServletPath("/internal/prometheus/extra");
      filter.doFilter(other, new MockHttpServletResponse(), (a, b) -> downstream.incrementAndGet());
      assertEquals(1, downstream.get());
      MockHttpServletRequest post =
          new MockHttpServletRequest("POST", PrometheusMetricsFilter.PATH);
      post.setServletPath(PrometheusMetricsFilter.PATH);
      MockHttpServletResponse response = new MockHttpServletResponse();
      filter.doFilter(post, response, (a, b) -> fail("must not enter chain"));
      assertEquals(405, response.getStatus());
    }
    MockHttpServletRequest request =
        new MockHttpServletRequest("GET", PrometheusMetricsFilter.PATH);
    request.setServletPath(PrometheusMetricsFilter.PATH);
    MockHttpServletResponse response = new MockHttpServletResponse();
    new PrometheusMetricsFilter(PlatformMetrics.DISABLED, null)
        .doFilter(request, response, (a, b) -> fail());
    assertEquals(404, response.getStatus());
  }

  /** 后台执行保留原始受检异常，运行指标不能改变调度器重试判断。 */
  @Test
  public void checkedFailureAndDisabledModePreserveBehavior() throws Exception {
    Exception original = new Exception("business-private-message");
    try (PlatformMetrics metrics = new PlatformMetrics(true)) {
      try {
        metrics.measureChecked(
            PlatformMetrics.Operation.DISPATCH,
            () -> {
              throw original;
            });
        fail();
      } catch (Exception expected) {
        assertSame(original, expected);
      }
      assertEquals(
          1,
          value(
              metrics,
              "reconcile_platform_operations_total",
              "operation=\"DISPATCH\"",
              "outcome=\"ERROR\""),
          0);
      assertEquals(0, value(metrics, "reconcile_platform_inflight", "operation=\"DISPATCH\""), 0);
      assertFalse(metrics.scrape().contains(original.getMessage()));
    }
    Receipt expected = new Receipt("id", "ACCEPTED");
    assertSame(
        expected,
        PlatformMetrics.DISABLED.measure(PlatformMetrics.Operation.EVIDENCE, () -> expected));
    assertEquals("", PlatformMetrics.DISABLED.scrape());
    try (PlatformMetrics metrics = new PlatformMetrics(true)) {
      try {
        new PrometheusMetricsFilter(metrics, "short");
        fail();
      } catch (IllegalArgumentException valid) {
      }
    }
  }
}
