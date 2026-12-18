package io.reconcile.rpc;

import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.security.Signatures;
import io.reconcile.api.support.Json;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** 统一签名/大小检查与错误映射；具体平台处理器在服务端模块装配。 */
public final class AuthenticatedEvidenceEndpoint implements EvidenceRpc {
  /** 已认证后才调用的上报处理器，可注入平台服务或租户路由入口。 */
  public interface Handler {
    /** 提交并在持久化成功后返回回执。 */
    Receipt submit(String principal, EvidenceEvent event);
  }
  /** 可信主体到密钥的只读快照。 */
  private final Map<String, String> secrets;
  /** 公共业务处理入口。 */
  private final Handler handler;
  /** 校验配置并固定路由，调用方不能通过事件传入任意目标接口。 */
  public AuthenticatedEvidenceEndpoint(Map<String, String> secrets, Handler handler) {
    this.secrets = Collections.unmodifiableMap(new LinkedHashMap<>(secrets));
    this.handler = Objects.requireNonNull(handler, "handler");
    if (secrets.isEmpty() || secrets.values().stream().anyMatch(s -> s == null || s.length() < 16))
      throw new IllegalArgumentException("RPC secrets required");
  }
  /** 所有异常转换为通用回执；只将认证成功的主体交给业务入口。 */
  public String submit(String envelope) {
    RpcReply r = new RpcReply();
    try {
      if (envelope == null || envelope.getBytes(StandardCharsets.UTF_8).length > 2097152)
        throw new ProtocolException(413, "Envelope too large");
      SignedMessage signed = Json.read(envelope, SignedMessage.class);
      if (signed == null || !Signatures.verify(signed, secrets.get(signed.principal)))
        throw new ProtocolException(401, "Invalid signature");
      EvidenceEvent event = Json.read(signed.body, EvidenceEvent.class);
      if (event == null) throw new IllegalArgumentException("Evidence required");
      r.receipt = handler.submit(signed.principal, event);
      if (r.receipt == null) throw new IllegalStateException("Receipt required");
      r.code = 200;
    } catch (ProtocolException e) {
      r.code = e.status;
      r.message = "Request rejected";
    } catch (IllegalArgumentException e) {
      r.code = 400;
      r.message = "Invalid request";
    } catch (Exception e) {
      r.code = 503;
      r.message = "Platform unavailable";
    }
    return Json.write(r);
  }
}
