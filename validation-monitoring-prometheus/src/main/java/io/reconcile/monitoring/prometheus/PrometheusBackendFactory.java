package io.reconcile.monitoring.prometheus;

import io.micrometer.prometheus.*;
import io.reconcile.monitoring.spi.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Prometheus 指标后端；Grafana 和 Alertmanager 在服务外消费指标与告警。 */
public final class PrometheusBackendFactory implements MonitoringBackendFactory {
  /** 固定插件标识，作为部署配置值。 */
  public String type() {
    return "PROMETHEUS";
  }
  /** 创建独立的拉取型注册表，无后台发送线程。 */
  public MonitoringBackend create() {
    return new Backend();
  }
  /** 拥有私有注册表的后端实例。 */
  private static final class Backend implements MonitoringBackend {
    /** 避免 JVM 全局注册表引起实例和测试串扰。 */
    private final PrometheusMeterRegistry registry =
        new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
    /** 为双通道部署区分来源，防止同一存储中的两份指标被误相加。 */
    private Backend() {
      registry.config().commonTags("monitoring_transport", "PULL");
    }
    /** 资源只销毁一次。 */
    private final AtomicBoolean closed = new AtomicBoolean();
    /** 通用埋点注册到此注册表。 */
    public PrometheusMeterRegistry registry() {
      return registry;
    }
    /** 本后端提供 Prometheus 格式。 */
    public boolean supportsPrometheus() {
      return true;
    }
    /** 纯内存抓取；认证由部署端 HTTP 过滤器负责。 */
    public String scrape() {
      return registry.scrape();
    }
    /** 关闭拥有的注册表。 */
    public void close() {
      if (closed.compareAndSet(false, true)) registry.close();
    }
  }
}
