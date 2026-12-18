package io.reconcile;

import static org.junit.Assert.*;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.reconcile.monitoring.MonitoringBackends;
import io.reconcile.monitoring.skywalking.SkyWalkingBackendFactory;
import io.reconcile.monitoring.spi.*;
import io.reconcile.server.monitoring.*;
import java.util.*;
import org.junit.Test;
import org.springframework.boot.context.properties.bind.*;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.mock.web.*;

/** 适配器选择、双写、失败清理、无 Agent 拦截与独立鉴权的契约验证。 */
public class MonitoringBackendTest {
  /** 测试后端：仅内存计数，不伪装成真实 SkyWalking 上报。 */
  private static final class MemoryBackend implements MonitoringBackend {
    /** 独立注册表用于断言分发。 */
    final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    /** 记录关闭次数，检查复合组件资源所有权。 */
    int closes;
    /** 测试访问真实 Micrometer 实现。 */
    public SimpleMeterRegistry registry() {
      return registry;
    }
    /** 记录生命周期并释放。 */
    public void close() {
      closes++;
      registry.close();
    }
  }
  /** 创建显式工厂，不使用生产 SPI 文件注册测试实现。 */
  private MonitoringBackendFactory factory(String type, MemoryBackend backend) {
    return new MonitoringBackendFactory() {
      /** 返回测试插件标识。 */
      public String type() {
        return type;
      }
      /** 返回生命周期由被测组件接管的实例。 */
      public MonitoringBackend create() {
        return backend;
      }
    };
  }
  /** 一次平台操作向两个后端各写一次，不因重复配置而重复计数。 */
  @Test
  public void compositeWritesOnceAndClosesOnce() {
    MemoryBackend a = new MemoryBackend(), b = new MemoryBackend();
    MonitoringBackend combined =
        MonitoringBackends.open(
            Arrays.asList("A", "b", "A"), Arrays.asList(factory("A", a), factory("B", b)));
    PlatformMetrics metrics = new PlatformMetrics(combined);
    assertEquals("ok", metrics.measure(PlatformMetrics.Operation.EVIDENCE, () -> "ok"));
    metrics.resultCommitted("DIFF");
    PlatformTest.database()
        .tx(
            c -> {
              metrics
                  .business()
                  .event(
                      io.reconcile.api.model.Models.ValidationType.PAIR_COMPARE,
                      BusinessMetrics.Event.CASE_CREATED);
              return null;
            });
    for (MemoryBackend target : Arrays.asList(a, b)) {
      assertEquals(
          1,
          target
              .registry
              .get("reconcile.business.case.created")
              .tag("validation_type", "PAIR_COMPARE")
              .counter()
              .count(),
          0);
      assertEquals(
          1,
          target
              .registry
              .get("reconcile.platform.operations")
              .tags("operation", "EVIDENCE", "outcome", "SUCCESS")
              .counter()
              .count(),
          0);
      assertEquals(
          1,
          target
              .registry
              .get("reconcile.platform.operation.duration")
              .tag("operation", "EVIDENCE")
              .timer()
              .count());
      assertEquals(
          0,
          target
              .registry
              .get("reconcile.platform.inflight")
              .tag("operation", "EVIDENCE")
              .gauge()
              .value(),
          0);
      assertEquals(
          1,
          target
              .registry
              .get("reconcile.platform.result.changes")
              .tag("status", "DIFF")
              .counter()
              .count(),
          0);
    }
    metrics.close();
    metrics.close();
    assertEquals(1, a.closes);
    assertEquals(1, b.closes);
  }
  /** 未开启监控不加载插件；配置错误仅在显式启用时报告。 */
  @Test
  public void disabledDoesNotRequireAdapters() {
    MonitoringProperties p = new MonitoringProperties();
    p.setBackends(Collections.singletonList("MISSING"));
    try (PlatformMetrics m = new PlatformMonitoringConfiguration().platformMetrics(p)) {
      assertFalse(m.enabled());
    }
    p.setEnabled(true);
    assertThrows(
        IllegalStateException.class,
        () -> new PlatformMonitoringConfiguration().platformMetrics(p));
  }
  /** SPI 发现 SkyWalking 工厂不会初始化 Agent；只选 Prometheus 可以正常抓取。 */
  @Test
  public void prometheusDoesNotActivateUnselectedSkyWalking() {
    try (PlatformMetrics metrics = new PlatformMetrics(true)) {
      assertTrue(metrics.prometheusEnabled());
      metrics.measure(PlatformMetrics.Operation.EVIDENCE, () -> 1);
      assertTrue(metrics.scrape().contains("reconcile_platform_operations_total"));
    }
  }
  /** 防止没有 Agent 时静默丢数据；失败后释放创建锁，允许再次启动。 */
  @Test
  public void skyWalkingWithoutAgentFailsClearly() {
    for (int i = 0; i < 2; i++) {
      IllegalStateException error =
          assertThrows(IllegalStateException.class, () -> new SkyWalkingBackendFactory().create());
      assertTrue(error.getMessage().contains("-javaagent"));
    }
  }
  /** 后端创建失败时回收已经成功创建的后端，保持原始异常。 */
  @Test
  public void partialInitializationClosesEarlierBackend() {
    MemoryBackend first = new MemoryBackend();
    MonitoringBackendFactory failing =
        new MonitoringBackendFactory() {
          /** 故障后端类型。 */
          public String type() {
            return "FAIL";
          }
          /** 模拟依赖初始化异常。 */
          public MonitoringBackend create() {
            throw new IllegalStateException("injected");
          }
        };
    assertThrows(
        IllegalStateException.class,
        () ->
            MonitoringBackends.open(
                Arrays.asList("A", "FAIL"), Arrays.asList(factory("A", first), failing)));
    assertEquals(1, first.closes);
  }
  /** 类型错误与重复工厂拒绝在创建之前，避免部分启用。 */
  @Test
  public void invalidSelectionsFailBeforeCreation() {
    MemoryBackend backend = new MemoryBackend();
    assertThrows(
        IllegalArgumentException.class,
        () -> MonitoringBackends.open(Collections.emptyList(), Collections.emptyList()));
    assertThrows(
        IllegalArgumentException.class,
        () -> MonitoringBackends.open(Arrays.asList("../bad"), Collections.emptyList()));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            MonitoringBackends.open(
                Arrays.asList("A"), Arrays.asList(factory("A", backend), factory("a", backend))));
    assertEquals(0, backend.closes);
  }
  /** 非抓取型后端无需监控 Token，专用 HTTP 路径必须为 404。 */
  @Test
  public void pushOnlyBackendDoesNotExposePrometheus() throws Exception {
    try (PlatformMetrics metrics = new PlatformMetrics(new MemoryBackend())) {
      PrometheusMetricsFilter filter = new PrometheusMetricsFilter(metrics, null);
      MockHttpServletRequest request =
          new MockHttpServletRequest("GET", PrometheusMetricsFilter.PATH);
      request.setServletPath(PrometheusMetricsFilter.PATH);
      MockHttpServletResponse response = new MockHttpServletResponse();
      filter.doFilter(request, response, new MockFilterChain());
      assertEquals(404, response.getStatus());
      assertEquals("", response.getContentAsString());
    }
  }
  /** YAML 中逗号分隔字符串可绑定为列表，匹配环境变量的部署方式。 */
  @Test
  public void commaSeparatedBackendsBind() {
    Map<String, Object> values = new HashMap<>();
    values.put("validation.server.monitoring.backends", "PROMETHEUS,SKYWALKING");
    MonitoringProperties p =
        new Binder(new MapConfigurationPropertySource(values))
            .bind("validation.server.monitoring", Bindable.of(MonitoringProperties.class))
            .get();
    assertEquals(Arrays.asList("PROMETHEUS", "SKYWALKING"), p.getBackends());
  }
}
