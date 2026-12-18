package io.reconcile.http.discovery;

import io.reconcile.api.http.HttpJsonClient;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.transport.EvidenceTransport;
import io.reconcile.discovery.*;

/** 原生 HTTP 的可选发现包装；普通 SDK 用户不必引入注册中心依赖。 */
public final class DiscoveryHttpEvidenceTransport implements EvidenceTransport, AutoCloseable {
  /** 后台维护的地址目录，请求线程只从本地快照取地址。 */
  private final InstanceDirectory directory;
  /** 业务上报认证令牌，仅保存在内存中，不进入注册目录。 */
  private final String token;
  /** 单次网络调用的超时上限，单位毫秒。 */
  private final int timeout;
  /** 使用 REGISTRY 配置，直连继续使用已有 HttpEvidenceTransport。 */
  public DiscoveryHttpEvidenceTransport(DiscoveryOptions options, String token, int timeout)
      throws Exception {
    DiscoverySupport.validate(TransportProtocol.HTTP, options);
    if (options.getMode() != DiscoveryMode.REGISTRY
        || DiscoverySupport.nativeRegistry(options)
        || timeout < 1
        || timeout > 60000
        || token == null
        || token.trim().isEmpty())
      throw new IllegalArgumentException(
          "HTTP discovery requires REGISTRY, token and finite timeout");
    directory =
        new InstanceDirectory(
            Registries.open(options, TransportProtocol.HTTP),
            options,
            TransportProtocol.HTTP,
            "Reconcile.Evidence.Service");
    this.token = token;
    this.timeout = timeout;
  }

  /** 向选中的平台实例上报事件并返回接收回执；异常交由 SDK 原有投递策略处理。 */
  public Receipt send(EvidenceEvent event) throws java.io.IOException {
    ServiceInstance i = directory.select();
    return new HttpJsonClient((i.secure ? "https://" : "http://") + i.authority(), token, timeout)
        .post("/evidence", event, Receipt.class);
  }

  /** 释放本对象拥有的注册或网络资源；调用方应在 Spring Bean 销毁时执行。 */
  public void close() {
    directory.close();
  }
}
