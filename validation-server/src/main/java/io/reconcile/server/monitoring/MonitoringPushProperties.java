package io.reconcile.server.monitoring;

import java.time.Duration;
import java.util.*;

/** 主动推送部署参数，仅选择 OTLP 后校验；普通 Spring 可用 toOptions 交给监控 SPI。 */
public final class MonitoringPushProperties {
  /** 完整 OTLP/HTTP 指标入口，例如 Collector 的 /v1/metrics；不提供默认远程地址。 */
  private String endpoint;
  /** 后台采集周期，默认十五秒；业务线程不进行发送。 */
  private Duration interval = Duration.ofSeconds(15);
  /** 单次发送超时，默认五秒且必须小于采集周期。 */
  private Duration timeout = Duration.ofSeconds(5);
  /** Prometheus job 对应的服务资源名，默认匹配仓库看板。 */
  private String serviceName = "reconcile-platform";
  /** 部署实例唯一名称，由运维显式配置，避免多节点累计值混写。 */
  private String instanceId;
  /** 发送给 Collector 或认证代理的 HTTP 头；与抓取令牌完全独立，不输出日志。 */
  private Map<String, String> headers = new LinkedHashMap<>();
  /** 获取 OTLP 完整接收地址。 */
  public String getEndpoint() {
    return endpoint;
  }
  /** 设置 OTLP 完整接收地址。 */
  public void setEndpoint(String value) {
    endpoint = value;
  }
  /** 获取采集周期。 */
  public Duration getInterval() {
    return interval;
  }
  /** 绑定 Spring 的 15s / PT15S 时长。 */
  public void setInterval(Duration value) {
    interval = value;
  }
  /** 获取发送超时。 */
  public Duration getTimeout() {
    return timeout;
  }
  /** 设置有限发送超时。 */
  public void setTimeout(Duration value) {
    timeout = value;
  }
  /** 获取服务资源名。 */
  public String getServiceName() {
    return serviceName;
  }
  /** 设置部署服务资源名，不使用业务请求值。 */
  public void setServiceName(String value) {
    serviceName = value;
  }
  /** 获取当前进程实例名。 */
  public String getInstanceId() {
    return instanceId;
  }
  /** 设置不同部署实例的唯一名称。 */
  public void setInstanceId(String value) {
    instanceId = value;
  }
  /** 获取启动配置认证头，不提供管理 API 查询入口。 */
  public Map<String, String> getHeaders() {
    return headers;
  }
  /** 设置启动配置认证头。 */
  public void setHeaders(Map<String, String> value) {
    headers = value;
  }
  /** 将类型化配置复制为 SPI 参数，禁止接收端或定时线程反向修改 Spring 配置。 */
  public Map<String, String> toOptions() {
    Map<String, String> options = new LinkedHashMap<>();
    options.put("endpoint", endpoint);
    options.put("instanceId", instanceId);
    options.put("serviceName", serviceName);
    options.put("interval", Objects.requireNonNull(interval, "push.interval").toString());
    options.put("timeout", Objects.requireNonNull(timeout, "push.timeout").toString());
    Objects.requireNonNull(headers, "push.headers")
        .forEach((name, value) -> options.put("header." + name, value));
    return options;
  }
}
