package io.reconcile.discovery;

import java.util.*;

/** 注册中心传输的实例快照，只保存公开路由信息，禁止放置密钥或业务结果。 */
public final class ServiceInstance {
  /** 每次进程启动的新标识，避免旧进程注销误删新进程实例。 */
  public String id;
  /** 可访问的主机名或 IP，不允许 URL、路径或通配地址。 */
  public String host;
  /** 协议监听端口。 */
  public int port;
  /** 网络协议；OPENFEIGN 发布和解析为 HTTP。 */
  public TransportProtocol protocol;
  /** group、uniqueId 或 servant，必须与当前客户端期望一致。 */
  public String alias;
  /** 此入口是否启用 TLS；客户端必须具有一致配置。 */
  public boolean secure;
  /** JSON 反序列化使用。 */
  public ServiceInstance() {}
  /** 构造可验证的路由信息。 */
  public ServiceInstance(
      String id, String host, int port, TransportProtocol protocol, String alias, boolean secure) {
    this.id = id;
    this.host = host;
    this.port = port;
    this.protocol = protocol.wire();
    this.alias = alias;
    this.secure = secure;
    validate();
  }
  /** 验证注册数据，不允许通配地址成为客户端目标。 */
  public void validate() {
    if (id == null
        || !id.matches("[A-Za-z0-9_.-]{1,150}")
        || host == null
        || !host.matches("[A-Za-z0-9_.:-]{1,253}")
        || "0.0.0.0".equals(host)
        || "::".equals(host)
        || port < 1
        || port > 65535
        || protocol == null
        || alias == null
        || !alias.matches("[A-Za-z0-9_.-]{1,150}"))
      throw new IllegalArgumentException("Invalid advertised service instance");
  }
  /** IPv6 地址用于 URL 时加方括号。 */
  public String authority() {
    return (host.contains(":") ? "[" + host + "]" : host) + ":" + port;
  }
  /** 独立快照避免注册后被外部修改。 */
  public ServiceInstance copy() {
    return new ServiceInstance(id, host, port, protocol, alias, secure);
  }
}
