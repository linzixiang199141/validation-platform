package io.reconcile.rpc;

import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.security.Signatures;
import io.reconcile.api.support.Json;
import io.reconcile.api.transport.EvidenceTransport;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/** 框架无关的签名上报流程；具体代理的生命周期由 Spring Bean 或调用方持有。 */
public final class RpcEvidenceTransport implements EvidenceTransport {
  /** 已建立的协议代理。 */
  private final EvidenceRpc client;
  /** 部署配置的认证主体。 */
  private final String principal;
  /** 主体独立密钥，禁止记录日志。 */
  private final String secret;
  /** 固定调用代理和身份；一次采集只发送一次，由 SDK 统一决定重试。 */
  public RpcEvidenceTransport(EvidenceRpc client, String principal, String secret) {
    this.client = Objects.requireNonNull(client, "client");
    Json.id(principal);
    if (secret == null || secret.length() < 16)
      throw new IllegalArgumentException("RPC secret at least 16 characters");
    this.principal = principal;
    this.secret = secret;
  }
  /** 签名后调用协议代理；严格校验应用状态，失败绝不返回成功回执。 */
  public Receipt send(EvidenceEvent event) {
    String body = Json.write(Signatures.sign(principal, secret, event));
    if (body.getBytes(StandardCharsets.UTF_8).length > 2097152)
      throw new ProtocolException(413, "RPC envelope too large");
    String response = client.submit(body);
    if (response == null || response.getBytes(StandardCharsets.UTF_8).length > 2097152)
      throw new IllegalStateException("Invalid RPC reply");
    RpcReply r = Json.read(response, RpcReply.class);
    if (r.code != 200)
      throw new ProtocolException(
          r.code >= 400 && r.code <= 599 ? r.code : 502, "Platform RPC rejected: " + r.code);
    if (r.receipt == null || r.receipt.id == null || r.receipt.status == null)
      throw new IllegalStateException("Missing receipt");
    return r.receipt;
  }
}
