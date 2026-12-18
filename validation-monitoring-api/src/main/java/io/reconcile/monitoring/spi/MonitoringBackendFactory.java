package io.reconcile.monitoring.spi;

/** 部署侧监控插件工厂。通过 Java SPI 发现，无 Spring 或平台服务依赖。 */
public interface MonitoringBackendFactory {
  /** 唯一大写类型，例如 PROMETHEUS、SKYWALKING；插件重名时拒绝启动。 */
  String type();
  /** 仅在配置选中时创建适配器；缺少必要运行条件必须给出明确异常，不能静默失效。 */
  MonitoringBackend create();
  /** 带部署参数的可选扩展入口；旧后端保持兼容，但拒绝不支持的非空参数，避免静默配置失效。 */
  default MonitoringBackend create(java.util.Map<String, String> options) {
    if (options != null && !options.isEmpty())
      throw new IllegalArgumentException("Monitoring backend does not accept options: " + type());
    return create();
  }
}
