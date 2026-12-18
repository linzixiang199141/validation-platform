package io.reconcile.monitoring.otlp;

import io.micrometer.core.instrument.MeterRegistry;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.exporter.otlp.http.metrics.OtlpHttpMetricExporter;
import io.opentelemetry.exporter.otlp.http.metrics.OtlpHttpMetricExporterBuilder;
import io.opentelemetry.instrumentation.micrometer.v1_5.OpenTelemetryMeterRegistry;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.common.export.RetryPolicy;
import io.opentelemetry.sdk.metrics.*;
import io.opentelemetry.sdk.metrics.export.*;
import io.opentelemetry.sdk.resources.Resource;
import io.reconcile.monitoring.spi.*;
import java.net.URI;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** 官方 Micrometer 桥接与 OTLP/HTTP Protobuf 推送适配；独立 SDK，无全局注册或 Spring 依赖。 */
public final class OtlpBackendFactory implements MonitoringBackendFactory {
  /** 与配置 backends 中的 OTLP 对应。 */
  @Override
  public String type() {
    return "OTLP";
  }
  /** 不猜测接收地址或实例身份；无显式参数时拒绝启动。 */
  @Override
  public MonitoringBackend create() {
    return create(Collections.emptyMap());
  }
  /** 校验部署参数并创建唯一后台采集器，业务线程只写内存聚合。 */
  @Override
  public MonitoringBackend create(Map<String, String> options) {
    Map<String, String> settings = new LinkedHashMap<>(Objects.requireNonNull(options, "options"));
    for (String key : settings.keySet())
      if (!Arrays.asList("endpoint", "interval", "timeout", "serviceName", "instanceId")
              .contains(key)
          && !key.startsWith("header."))
        throw new IllegalArgumentException("Unknown OTLP option: " + key);
    String endpoint = required(settings, "endpoint");
    URI uri;
    try {
      uri = URI.create(endpoint);
    } catch (IllegalArgumentException error) {
      throw new IllegalArgumentException("OTLP endpoint must be an HTTP(S) metrics URL");
    }
    if (!("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))
        || uri.getHost() == null
        || uri.getUserInfo() != null
        || uri.getFragment() != null
        || uri.getQuery() != null
        || uri.getPath() == null
        || !uri.getPath().endsWith("/v1/metrics"))
      throw new IllegalArgumentException(
          "OTLP endpoint must be HTTP(S), end with /v1/metrics and have no embedded credentials/query");
    String serviceName = settings.getOrDefault("serviceName", "reconcile-platform");
    String instanceId = required(settings, "instanceId");
    validateIdentity(serviceName);
    validateIdentity(instanceId);
    Duration interval = duration(settings, "interval", "PT15S", 1000, 3600000);
    Duration timeout = duration(settings, "timeout", "PT5S", 100, 30000);
    if (timeout.compareTo(interval) >= 0)
      throw new IllegalArgumentException("OTLP timeout must be less than interval");
    OtlpHttpMetricExporterBuilder builder =
        OtlpHttpMetricExporter.builder()
            .setEndpoint(endpoint)
            .setTimeout(timeout)
            .setAggregationTemporalitySelector(AggregationTemporalitySelector.alwaysCumulative())
            // 不堆积每周期快照；当前快照最多尝试三次，下一周期重发累计值。
            .setRetryPolicy(
                RetryPolicy.builder()
                    .setMaxAttempts(3)
                    .setInitialBackoff(Duration.ofMillis(100))
                    .setMaxBackoff(Duration.ofSeconds(1))
                    .setBackoffMultiplier(2)
                    .build());
    for (Map.Entry<String, String> entry : settings.entrySet())
      if (entry.getKey().startsWith("header.")) {
        String name = entry.getKey().substring(7), value = entry.getValue();
        if (!name.matches("[A-Za-z0-9-]+")
            || value == null
            || value.indexOf('\r') >= 0
            || value.indexOf('\n') >= 0
            || Arrays.asList("host", "content-type", "content-length", "content-encoding")
                .contains(name.toLowerCase(Locale.ROOT)))
          throw new IllegalArgumentException("Invalid OTLP header configuration");
        builder.addHeader(name, value);
      }
    OtlpHttpMetricExporter exporter = builder.build();
    PeriodicMetricReader reader = null;
    SdkMeterProvider provider = null;
    MeterRegistry registry = null;
    try {
      reader = PeriodicMetricReader.builder(exporter).setInterval(interval).build();
      SdkMeterProviderBuilder providerBuilder =
          SdkMeterProvider.builder()
              .setResource(
                  Resource.create(
                      Attributes.builder()
                          .put("service.name", serviceName)
                          .put("service.instance.id", instanceId)
                          .build()))
              .registerMetricReader(reader);
      // 保持现有 Prometheus 桶及秒单位，显式 View 不依赖桥接版本的默认桶。
      List<Double> operationBuckets = Arrays.asList(.005, .025, .1, .5, 1., 5., 15.);
      List<Double> businessBuckets =
          Arrays.asList(.005, .025, .1, .5, 1., 5., 15., 30., 60., 300., 3600.);
      view(providerBuilder, "reconcile.platform.operation.duration.seconds", operationBuckets);
      view(providerBuilder, "reconcile.business.stage.duration.seconds", businessBuckets);
      view(providerBuilder, "reconcile.business.rule.execution.seconds", businessBuckets);
      provider = providerBuilder.build();
      OpenTelemetrySdk sdk = OpenTelemetrySdk.builder().setMeterProvider(provider).build();
      registry = OpenTelemetryMeterRegistry.builder(sdk).setPrometheusMode(true).build();
      registry.config().commonTags("monitoring_transport", "PUSH");
      return new Backend(registry, provider, timeout);
    } catch (RuntimeException | LinkageError failure) {
      if (registry != null) registry.close();
      if (provider != null) provider.shutdown();
      else if (reader != null) reader.shutdown();
      else exporter.shutdown();
      throw failure;
    }
  }
  /** 根据固定指标名声明直方图，推送接收后可直接复用秒单位的 Grafana 面板。 */
  private static void view(SdkMeterProviderBuilder builder, String name, List<Double> buckets) {
    builder.registerView(
        InstrumentSelector.builder().setName(name).setType(InstrumentType.HISTOGRAM).build(),
        View.builder().setAggregation(Aggregation.explicitBucketHistogram(buckets)).build());
  }
  /** 必填项为空时只输出字段名称，不泄露地址或认证信息。 */
  private static String required(Map<String, String> options, String name) {
    String value = options.get(name);
    if (value == null || value.trim().isEmpty())
      throw new IllegalArgumentException("OTLP " + name + " is required");
    return value;
  }
  /** 服务/实例身份是部署级标签，限制格式与长度；多节点必须配置不同 instanceId。 */
  private static void validateIdentity(String value) {
    if (value == null || !value.matches("[A-Za-z0-9][A-Za-z0-9_.:-]{0,127}"))
      throw new IllegalArgumentException(
          "OTLP serviceName/instanceId must be a bounded deployment identifier");
  }
  /** ISO-8601 时长范围校验，避免忙循环或无界网络等待。 */
  private static Duration duration(
      Map<String, String> options, String name, String fallback, long min, long max) {
    Duration value;
    try {
      value = Duration.parse(options.getOrDefault(name, fallback));
    } catch (RuntimeException error) {
      throw new IllegalArgumentException("Invalid OTLP " + name + " duration");
    }
    if (value.compareTo(Duration.ofMillis(min)) < 0 || value.compareTo(Duration.ofMillis(max)) > 0)
      throw new IllegalArgumentException("OTLP " + name + " is outside supported range");
    return value;
  }
  /** 拥有一套采集、内存聚合和网络发送生命周期；不开放抓取端点。 */
  private static final class Backend implements MonitoringBackend {
    /** Micrometer 写入门面；仅当前平台实例使用。 */
    private final MeterRegistry registry;
    /** 周期采集器及 exporter 由 provider 统一关闭。 */
    private final SdkMeterProvider provider;
    /** 关闭时最多等待的毫秒数；强杀不承诺最终刷新。 */
    private final long closeTimeoutMs;
    /** 防止重复关闭。 */
    private final AtomicBoolean closed = new AtomicBoolean();
    /** 保存当前实例拥有的资源。 */
    private Backend(MeterRegistry registry, SdkMeterProvider provider, Duration timeout) {
      this.registry = registry;
      this.provider = provider;
      this.closeTimeoutMs = timeout.toMillis();
    }
    /** 业务打点共享本地注册表，不调用远程 HTTP。 */
    @Override
    public MeterRegistry registry() {
      return registry;
    }
    /** 有界关闭并尝试发送最后一批；网络异常不使应用退出失败。 */
    @Override
    public void close() {
      if (!closed.compareAndSet(false, true)) return;
      try {
        provider.shutdown().join(closeTimeoutMs, TimeUnit.MILLISECONDS);
      } finally {
        registry.close();
      }
    }
  }
}
