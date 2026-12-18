package io.reconcile.monitoring.spi;

import io.micrometer.core.instrument.MeterRegistry;

/** 平台监控适配实例。只提供内存打点注册表；远程上报由适配器或 Agent 异步负责。 */
public interface MonitoringBackend extends AutoCloseable {
  /** 返回固定注册表，生命周期内不得替换；业务模块只依赖此通用接口。 */
  MeterRegistry registry();
  /** 是否提供 Prometheus 格式抓取；推送式后端默认不开放该入口。 */
  default boolean supportsPrometheus() {
    return false;
  }
  /** 返回本地指标文本，不允许在抓取时查询业务数据库或同步请求远程监控服务。 */
  default String scrape() {
    return "";
  }
  /** 释放适配器拥有的资源，必须支持重复关闭，不关闭部署方的外部监控服务。 */
  @Override
  void close();
}
