package io.reconcile.server.notification;

import java.util.*;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 部署级业务通知配置；默认关闭，不影响SDK，也不要求业务库增加表。 */
@ConfigurationProperties(prefix = "validation.server.notifications")
public class NotificationProperties {
  /** 是否登记并发送新通知；关闭期间不会回补历史结果。 */
  private boolean enabled;
  /** 每个租户独立轮询间隔毫秒，限制空轮询频率。 */
  private long pollMs = 1000;
  /** 租户→渠道引用→部署目标；单租户使用default。 */
  private Map<String, Map<String, Target>> channels = new LinkedHashMap<>();
  /** 读取总开关。 */
  public boolean isEnabled() {
    return enabled;
  }
  /** 设置部署开关。 */
  public void setEnabled(boolean v) {
    enabled = v;
  }
  /** 获取轮询间隔。 */
  public long getPollMs() {
    return pollMs;
  }
  /** 设置轮询间隔，启动时统一校验。 */
  public void setPollMs(long v) {
    pollMs = v;
  }
  /** 获取部署渠道配置。 */
  public Map<String, Map<String, Target>> getChannels() {
    return channels;
  }
  /** 绑定租户专属渠道，禁止从HTTP请求调用。 */
  public void setChannels(Map<String, Map<String, Target>> v) {
    channels = v;
  }
  /** 单个可信目标，页面不会得到地址及凭据。 */
  public static class Target {
    /** 渠道显示名称。 */
    private String title;
    /** 渠道扩展类型，默认通用JSON Webhook。 */
    private String type = "WEBHOOK";
    /** 运维指定的固定通知地址。 */
    private String endpoint;
    /** 可选Bearer凭据，通过部署密钥注入。 */
    private String token;
    /** 获取名称。 */
    public String getTitle() {
      return title;
    }
    /** 设置名称。 */
    public void setTitle(String v) {
      title = v;
    }
    /** 获取渠道类型。 */
    public String getType() {
      return type;
    }
    /** 设置渠道类型。 */
    public void setType(String v) {
      type = v;
    }
    /** 获取固定地址，仅内部发送器使用。 */
    public String getEndpoint() {
      return endpoint;
    }
    /** 设置固定地址。 */
    public void setEndpoint(String v) {
      endpoint = v;
    }
    /** 获取认证凭据，禁止日志输出。 */
    public String getToken() {
      return token;
    }
    /** 通过部署绑定认证凭据。 */
    public void setToken(String v) {
      token = v;
    }
  }
}
