package io.reconcile.openfeign;

import io.reconcile.api.model.Models.*;
import io.reconcile.api.transport.EvidenceTransport;
import java.util.Objects;

/** SDK 的 Spring Cloud OpenFeign 通道；可由普通 Spring 手动装配，也可自动配置。 */
public final class OpenFeignEvidenceTransport implements EvidenceTransport {
  /** 已由 Spring Cloud 创建的 HTTP 代理。 */
  private final PlatformEvidenceClient client;
  /** 认证头仅驻留内存，禁止输出到日志。 */
  private final String authorization;
  /** 注入代理和部署密钥；不在业务采集回调中创建连接客户端。 */
  public OpenFeignEvidenceTransport(PlatformEvidenceClient client, String token) {
    this.client = Objects.requireNonNull(client, "client");
    if (token == null || token.trim().isEmpty())
      throw new IllegalArgumentException("Platform token required");
    this.authorization = "Bearer " + token;
  }
  /** 原样传递事件及幂等标识；所有网络/认证异常交由 SDK 既有发送策略处理。 */
  public Receipt send(EvidenceEvent event) {
    Receipt receipt = client.submit(authorization, event);
    if (receipt == null || receipt.id == null || receipt.status == null)
      throw new IllegalStateException("Empty platform receipt");
    return receipt;
  }
}
