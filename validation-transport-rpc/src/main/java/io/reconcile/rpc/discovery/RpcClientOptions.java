package io.reconcile.rpc.discovery;

import io.reconcile.discovery.*;

/** 所有协议客户端共用的地址模式与连接选项，不包含采集数据。 */
public final class RpcClientOptions {
  /** 固定直连地址；REGISTRY 模式禁止同时填写。 */
  private String address;
  /** group、uniqueId 或 Tars servant，必须与服务端一致。 */
  private String alias = "Reconcile.Evidence.Service";
  /** 单次网络调用超时，毫秒。 */
  private int timeoutMs = 3000;
  /** 注册发现配置；默认 DIRECT。 */
  private DiscoveryOptions discovery = new DiscoveryOptions();

  /** 读取直连目标地址，仅 DIRECT 模式使用。 */
  public String getAddress() {
    return address;
  }

  /** 设置直连目标地址，仅 DIRECT 模式使用。 */
  public void setAddress(String v) {
    address = v;
  }

  /** 读取服务分组或对象别名，必须与平台一致。 */
  public String getAlias() {
    return alias;
  }

  /** 设置服务分组或对象别名，必须与平台一致。 */
  public void setAlias(String v) {
    alias = v;
  }

  /** 读取单次网络超时，单位毫秒。 */
  public int getTimeoutMs() {
    return timeoutMs;
  }

  /** 设置单次网络超时，单位毫秒。 */
  public void setTimeoutMs(int v) {
    timeoutMs = v;
  }

  /** 读取地址模式和注册中心参数。 */
  public DiscoveryOptions getDiscovery() {
    return discovery;
  }

  /** 设置地址模式和注册中心参数。 */
  public void setDiscovery(DiscoveryOptions v) {
    discovery = v;
  }
  /** 在创建任何协议客户端前校验，不支持组合绝不回退。 */
  public void validate(TransportProtocol p) {
    DiscoverySupport.validate(p, discovery);
    if (discovery.isSecure() && p != TransportProtocol.GRPC)
      throw new IllegalArgumentException("TLS factory not implemented for " + p);
    if (timeoutMs < 1
        || timeoutMs > 60000
        || alias == null
        || !alias.matches("[A-Za-z0-9_.-]{1,150}"))
      throw new IllegalArgumentException("Invalid RPC timeout/alias");
    if (discovery.getMode() == DiscoveryMode.DIRECT && !DiscoverySupport.present(address))
      throw new IllegalArgumentException("DIRECT requires address");
    if (discovery.getMode() == DiscoveryMode.REGISTRY && DiscoverySupport.present(address))
      throw new IllegalArgumentException("REGISTRY conflicts with direct address");
  }
}
