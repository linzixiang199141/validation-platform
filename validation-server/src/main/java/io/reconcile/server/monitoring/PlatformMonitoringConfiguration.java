package io.reconcile.server.monitoring;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.*;

/** 平台部署装配：共享一份内存指标，专用抓取过滤器位于业务认证之前。 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(MonitoringProperties.class)
public class PlatformMonitoringConfiguration {
  /** 由容器管理生命周期；默认关闭，不影响既有应用启动。 */
  @Bean(destroyMethod = "close")
  public PlatformMetrics platformMetrics(MonitoringProperties properties) {
    if (!properties.isEnabled()) return new PlatformMetrics(false);
    java.util.Map<String, java.util.Map<String, String>> options = new java.util.LinkedHashMap<>();
    if (properties.getBackends() != null
        && properties.getBackends().stream()
            .anyMatch(value -> value != null && "OTLP".equalsIgnoreCase(value.trim())))
      options.put("OTLP", properties.getPush().toOptions());
    io.reconcile.monitoring.spi.MonitoringBackend backend =
        io.reconcile.monitoring.MonitoringBackends.open(properties.getBackends(), options);
    try {
      return new PlatformMetrics(backend);
    } catch (RuntimeException | LinkageError failure) {
      backend.close();
      throw failure;
    }
  }
  /** 精确路径在过滤器内部复核；其余请求继续经过 -100 的业务认证。 */
  @Bean
  public FilterRegistrationBean<PrometheusMetricsFilter> prometheusMetricsFilter(
      PlatformMetrics metrics, MonitoringProperties properties) {
    FilterRegistrationBean<PrometheusMetricsFilter> bean =
        new FilterRegistrationBean<>(new PrometheusMetricsFilter(metrics, properties.getToken()));
    bean.setOrder(-110);
    bean.addUrlPatterns("/*");
    return bean;
  }
}
