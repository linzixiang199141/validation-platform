package io.reconcile.api.security;

import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.support.Json;

/** 平台内部可信租户上下文，必须由认证入口建立，禁止从业务 ThreadLocal 自动继承。 */
public final class TenantContext implements AutoCloseable {
  /** 线程隔离的当前租户，仅服务端认证和后台资源绑定可写。 */
  private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();
  /** 进入本作用域前的值，嵌套调用关闭时恢复。 */
  private final String previous;
  /** 防止重复关闭将外层上下文覆盖。 */
  private boolean closed;
  /** 固定可信租户。 */
  private TenantContext(String tenant) {
    Json.id(tenant);
    previous = CURRENT.get();
    CURRENT.set(tenant);
  }
  /** 由服务端身份映射或固定资源组创建作用域。 */
  public static TenantContext open(String tenant) {
    return new TenantContext(tenant);
  }
  /** 当前租户；单租户兼容模式可以为空。 */
  public static String current() {
    return CURRENT.get();
  }
  /** 路由数据库要求必须存在租户，缺失时拒绝，绝不回退默认库。 */
  public static String required() {
    String t = current();
    if (t == null) throw new ProtocolException(403, "Authenticated tenant required");
    return t;
  }
  /** 上报提示只能用于校验，不能授予租户身份。 */
  public static void verify(String supplied) {
    if (supplied != null && !supplied.equals(current()))
      throw new ProtocolException(403, "Tenant mismatch");
  }
  /** 恢复线程上下文，防止容器线程复用时串租户。 */
  public void close() {
    if (!closed) {
      if (previous == null) CURRENT.remove();
      else CURRENT.set(previous);
      closed = true;
    }
  }
}
