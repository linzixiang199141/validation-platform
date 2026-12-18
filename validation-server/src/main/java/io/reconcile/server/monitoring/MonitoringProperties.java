package io.reconcile.server.monitoring;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** 平台指标后端配置，支持独立或双写；与业务上报、管理 API 令牌分离，默认关闭。 */
@ConfigurationProperties(prefix = "validation.server.monitoring")
public final class MonitoringProperties {
  /** 是否启用内存埋点及选中的监控后端。 */
  private boolean enabled;
  /** 后端选择，支持 PROMETHEUS 拉取、OTLP 推送、SKYWALKING 或组合选择；默认保留原 Prometheus 行为。 */
  private java.util.List<String> backends =
      new java.util.ArrayList<>(java.util.Collections.singletonList("PROMETHEUS"));
  /** 返回部署选中的后端列表；未启用监控时不会加载任何实现。 */
  public java.util.List<String> getBackends() {
    return backends;
  }
  /** Spring 绑定 YAML 数组；类型及依赖是否可用在创建时统一校验。 */
  public void setBackends(java.util.List<String> backends) {
    this.backends = backends;
  }
  /** 仅允许抓取指标的独立令牌；选择 Prometheus 时至少 32 字符，通过部署密钥注入。 */
  private String token;
  /** 主动推送参数，仅选择 OTLP 时生效，不影响既有纯拉取部署。 */
  private MonitoringPushProperties push = new MonitoringPushProperties();
  /** 获取启动时绑定的推送配置。 */
  public MonitoringPushProperties getPush() {
    return push;
  }
  /** 设置推送配置；关闭监控时不会校验接收地址。 */
  public void setPush(MonitoringPushProperties value) {
    push = value;
  }
  /** 读取显式启用开关。 */
  public boolean isEnabled() {
    return enabled;
  }
  /** 由部署配置设置，不提供运行时修改接口。 */
  public void setEnabled(boolean enabled) {
    this.enabled = enabled;
  }
  /** 仅在认证过滤器装配时读取；禁止记录日志或返回前端。 */
  public String getToken() {
    return token;
  }
  /** 设置专用监控凭据，不复用业务应用身份。 */
  public void setToken(String token) {
    this.token = token;
  }
}
