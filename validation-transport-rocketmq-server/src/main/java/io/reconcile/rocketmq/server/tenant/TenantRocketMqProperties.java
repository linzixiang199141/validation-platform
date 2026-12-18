package io.reconcile.rocketmq.server.tenant;

import io.reconcile.rocketmq.server.config.RocketMqServerOptions;
import java.util.*;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 每租户独立 RocketMQ 配置，Topic、消费组、平台签名必须由可信部署侧绑定。 */
@ConfigurationProperties(prefix = "validation.server.tenant-rocketmq")
public final class TenantRocketMqProperties {
  /** tenantId 到 MQ 集群/队列配置。 */
  private Map<String, RocketMqServerOptions> tenants = new LinkedHashMap<>();
  /** 读取固定部署映射。 */
  public Map<String, RocketMqServerOptions> getTenants() {
    return tenants;
  }
  /** 绑定租户 MQ 资源。 */
  public void setTenants(Map<String, RocketMqServerOptions> value) {
    tenants = value;
  }
}
