package io.reconcile.server.tenant;

import java.util.*;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 多租户显式开关及可信配置，不允许从上报消息动态创建租户。 */
@ConfigurationProperties(prefix = "validation.server.tenancy")
public final class TenantProperties {
  /** 默认沿用单租户部署。 */
  private boolean enabled;
  /** tenantId 到固定资源定义。 */
  private Map<String, TenantDefinition> tenants = new LinkedHashMap<>();
  /** 读取启用开关。 */
  public boolean getEnabled() {
    return enabled;
  }
  /** 设置启用开关。 */
  public void setEnabled(boolean value) {
    enabled = value;
  }
  /** 读取配置租户。 */
  public Map<String, TenantDefinition> getTenants() {
    return tenants;
  }
  /** 绑定部署租户配置。 */
  public void setTenants(Map<String, TenantDefinition> value) {
    tenants = value;
  }
}
