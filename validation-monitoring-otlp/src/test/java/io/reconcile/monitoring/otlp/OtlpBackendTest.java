package io.reconcile.monitoring.otlp;

import static org.junit.Assert.*;

import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.Timer;
import io.opentelemetry.proto.collector.metrics.v1.ExportMetricsServiceRequest;
import io.opentelemetry.proto.metrics.v1.*;
import io.reconcile.monitoring.spi.MonitoringBackend;
import java.io.*;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.Test;

/** 真实本机 HTTP 接收和 Protobuf 解码测试，不连接用户 Prometheus/Collector。 */
public class OtlpBackendTest {
  /** 捕获请求正文、认证头与类型；通过有界队列等待实际异步发送。 */
  private static final class Receiver implements AutoCloseable {
    /** 本机随机端口服务。 */
    final HttpServer server;
    /** 独立处理慢响应，避免阻塞测试主线程。 */
    final ExecutorService executor = Executors.newCachedThreadPool();
    /** 最多保存二十个请求，测试代码不创建无界队列。 */
    final BlockingQueue<ExportMetricsServiceRequest> requests = new ArrayBlockingQueue<>(20);
    /** 可模拟 503 后恢复正常。 */
    final AtomicInteger status = new AtomicInteger(200);
    /** 慢接收端由测试释放。 */
    final CountDownLatch release = new CountDownLatch(1);
    /** 标记已经开始接收，供验证业务打点不会等待网络。 */
    final CountDownLatch entered = new CountDownLatch(1);
    /** 是否在响应前阻塞。 */
    volatile boolean slow;
    /** 最近收到的认证头。 */
    volatile String authorization;
    /** 最近收到的内容类型。 */
    volatile String contentType;
    /** 累计 HTTP 请求次数，关闭后应停止增加。 */
    final AtomicInteger calls = new AtomicInteger();
    /** 只监听回环地址并直接解析标准 OTLP Protobuf。 */
    Receiver() throws IOException {
      server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.setExecutor(executor);
      server.createContext(
          "/v1/metrics",
          exchange -> {
            try {
              calls.incrementAndGet();
              authorization = exchange.getRequestHeaders().getFirst("Authorization");
              contentType = exchange.getRequestHeaders().getFirst("Content-Type");
              requests.offer(ExportMetricsServiceRequest.parseFrom(exchange.getRequestBody()));
              entered.countDown();
              if (slow)
                try {
                  release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                  Thread.currentThread().interrupt();
                }
              exchange.getResponseHeaders().set("Content-Type", "application/x-protobuf");
              exchange.sendResponseHeaders(status.get(), -1);
            } finally {
              exchange.close();
            }
          });
      server.start();
    }
    /** 返回完整 Collector 风格 OTLP URL。 */
    String endpoint() {
      return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/metrics";
    }
    /** 等待一个确实包含指标的请求；若无后台推送则明确失败。 */
    ExportMetricsServiceRequest next() throws InterruptedException {
      ExportMetricsServiceRequest request = requests.poll(8, TimeUnit.SECONDS);
      assertNotNull("Expected periodic OTLP HTTP request", request);
      return request;
    }
    /** 释放慢响应并关闭监听线程。 */
    @Override
    public void close() {
      release.countDown();
      server.stop(0);
      executor.shutdownNow();
    }
  }
  /** 为短测试设置一秒周期和有限超时，实例身份固定且独立。 */
  private Map<String, String> options(String endpoint) {
    Map<String, String> values = new LinkedHashMap<>();
    values.put("endpoint", endpoint);
    values.put("instanceId", "test-node-1");
    values.put("interval", "PT1S");
    values.put("timeout", "PT0.3S");
    values.put("header.Authorization", "Bearer test-only-secret");
    return values;
  }
  /** 在请求中查找指定 OTLP 原始名称。 */
  private Metric metric(ExportMetricsServiceRequest request, String name) {
    for (ResourceMetrics resource : request.getResourceMetricsList())
      for (ScopeMetrics scope : resource.getScopeMetricsList())
        for (Metric metric : scope.getMetricsList())
          if (metric.getName().equals(name)) return metric;
    throw new AssertionError("Missing metric " + name);
  }
  /** 验证鉴权头、资源身份、累计计数、秒单位、显式桶和关闭生命周期。 */
  @Test
  public void periodicPushUsesStandardCumulativeProtocolAndSeconds() throws Exception {
    try (Receiver receiver = new Receiver()) {
      MonitoringBackend backend = new OtlpBackendFactory().create(options(receiver.endpoint()));
      try {
        assertFalse(backend.supportsPrometheus());
        assertEquals("", backend.scrape());
        backend
            .registry()
            .counter("reconcile.business.case.timeout", "validation_type", "PAIR_COMPARE")
            .increment(3);
        Timer timer =
            Timer.builder("reconcile.business.stage.duration")
                .tag("phase", "EVIDENCE_WAIT")
                .serviceLevelObjectives(Duration.ofMillis(5), Duration.ofSeconds(5))
                .register(backend.registry());
        timer.record(2, TimeUnit.SECONDS);
        ExportMetricsServiceRequest first = receiver.next();
        assertEquals("Bearer test-only-secret", receiver.authorization);
        assertTrue(receiver.contentType.startsWith("application/x-protobuf"));
        Map<String, String> attributes = new HashMap<>();
        first
            .getResourceMetrics(0)
            .getResource()
            .getAttributesList()
            .forEach(k -> attributes.put(k.getKey(), k.getValue().getStringValue()));
        assertEquals("reconcile-platform", attributes.get("service.name"));
        assertEquals("test-node-1", attributes.get("service.instance.id"));
        Metric count = metric(first, "reconcile.business.case.timeout");
        assertTrue(count.getSum().getIsMonotonic());
        assertEquals(
            AggregationTemporality.AGGREGATION_TEMPORALITY_CUMULATIVE,
            count.getSum().getAggregationTemporality());
        assertEquals(3, count.getSum().getDataPoints(0).getAsDouble(), 0);
        assertTrue(
            count.getSum().getDataPoints(0).getAttributesList().stream()
                .anyMatch(
                    k ->
                        k.getKey().equals("monitoring_transport")
                            && k.getValue().getStringValue().equals("PUSH")));
        HistogramDataPoint histogram =
            metric(first, "reconcile.business.stage.duration.seconds")
                .getHistogram()
                .getDataPoints(0);
        assertEquals(2, histogram.getSum(), .0001);
        assertEquals(1, histogram.getCount());
        assertEquals(
            Arrays.asList(.005, .025, .1, .5, 1., 5., 15., 30., 60., 300., 3600.),
            histogram.getExplicitBoundsList());
        assertEquals(histogram.getExplicitBoundsCount() + 1, histogram.getBucketCountsCount());
        assertEquals(1, histogram.getBucketCountsList().stream().mapToLong(Long::longValue).sum());
        backend
            .registry()
            .counter("reconcile.business.case.timeout", "validation_type", "PAIR_COMPARE")
            .increment(2);
        assertEquals(
            5,
            metric(receiver.next(), "reconcile.business.case.timeout")
                .getSum()
                .getDataPoints(0)
                .getAsDouble(),
            0);
      } finally {
        backend.close();
        backend.close();
      }
      int closedCount = receiver.calls.get();
      Thread.sleep(1300);
      assertEquals(closedCount, receiver.calls.get());
    }
  }
  /** 接收端失败后下一周期发送累计值，错误响应不清空已有计数。 */
  @Test
  public void failedReceiverDoesNotDiscardCumulativeCount() throws Exception {
    try (Receiver receiver = new Receiver()) {
      receiver.status.set(503);
      try (MonitoringBackend backend =
          new OtlpBackendFactory().create(options(receiver.endpoint()))) {
        backend.registry().counter("reconcile.test.counter").increment(4);
        assertEquals(
            4,
            metric(receiver.next(), "reconcile.test.counter")
                .getSum()
                .getDataPoints(0)
                .getAsDouble(),
            0);
        backend.registry().counter("reconcile.test.counter").increment(3);
        receiver.status.set(200);
        boolean recovered = false;
        for (int i = 0; i < 8 && !recovered; i++)
          recovered =
              metric(receiver.next(), "reconcile.test.counter")
                      .getSum()
                      .getDataPoints(0)
                      .getAsDouble()
                  == 7;
        assertTrue("Next cumulative snapshot must contain all seven events", recovered);
      }
    }
  }
  /** 模拟正在等待网络的发送器，业务线程仍可快速增加指标。 */
  @Test
  public void slowNetworkDoesNotBlockBusinessRecording() throws Exception {
    try (Receiver receiver = new Receiver()) {
      receiver.slow = true;
      try (MonitoringBackend backend =
          new OtlpBackendFactory().create(options(receiver.endpoint()))) {
        io.micrometer.core.instrument.Counter counter =
            backend.registry().counter("reconcile.test.counter");
        counter.increment();
        assertTrue(receiver.entered.await(5, TimeUnit.SECONDS));
        ExecutorService business = Executors.newSingleThreadExecutor();
        try {
          business
              .submit(
                  () -> {
                    for (int i = 0; i < 1000; i++) counter.increment();
                  })
              .get(1, TimeUnit.SECONDS);
        } finally {
          business.shutdownNow();
          receiver.release.countDown();
        }
      }
    }
  }
  /** 缺失配置、危险 URL、无界超时与非法头都在创建网络资源前拒绝。 */
  @Test
  public void invalidOptionsFailFast() {
    OtlpBackendFactory factory = new OtlpBackendFactory();
    assertThrows(IllegalArgumentException.class, factory::create);
    for (String[] invalid :
        new String[][] {
          {"endpoint", "file:///tmp/metrics"},
          {"endpoint", "http://user:secret@localhost/v1/metrics"},
          {"endpoint", "http://localhost:4318/"},
          {"endpoint", "http://localhost/v1/metrics?secret=x"},
          {"instanceId", ""},
          {"interval", "PT0S"},
          {"timeout", "PT60S"},
          {"header.Authorization", "secret\nmalformed"},
          {"header.Host", "host"},
          {"unknown", "value"}
        }) {
      Map<String, String> settings = options("http://127.0.0.1:1/v1/metrics");
      settings.put(invalid[0], invalid[1]);
      assertThrows(invalid[0], IllegalArgumentException.class, () -> factory.create(settings));
    }
  }
}
