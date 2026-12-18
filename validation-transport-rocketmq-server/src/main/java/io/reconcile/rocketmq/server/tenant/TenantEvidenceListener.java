package io.reconcile.rocketmq.server.tenant;

import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.security.Signatures;
import io.reconcile.api.support.Json;
import io.reconcile.rocketmq.consumer.RocketMqBatchListener;
import io.reconcile.server.tenant.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.apache.rocketmq.common.message.Message;

/** Topic 固定绑定租户；同时验证消息签名、主体归属、租户提示和应用范围。 */
public final class TenantEvidenceListener extends RocketMqBatchListener {
  /** 本消费入口绑定的租户。 */
  private final String tenant;
  /** 本消费入口绑定的 Topic。 */
  private final String topic;
  /** 本租户外部身份签名密钥。 */
  private final Map<String, String> secrets;
  /** 全局可信身份授权。 */
  private final TenantRegistry registry;
  /** 资源持有者，用于取得固定物理库入口。 */
  private final TenantResources resources;
  /** 固定 Topic 与租户关系，不从消息 body 决定目标数据库。 */
  public TenantEvidenceListener(
      String tenant,
      String topic,
      Map<String, String> secrets,
      TenantRegistry registry,
      TenantResources resources) {
    this.tenant = tenant;
    this.topic = topic;
    this.secrets = new HashMap<>(secrets);
    this.registry = registry;
    this.resources = resources;
  }
  /** 成功落库才返回；异常交给 RocketMQ 的重试/死信策略。 */
  public void onMessage(List<? extends Message> messages) {
    for (Message message : messages) {
      if (!topic.equals(message.getTopic())) throw new ProtocolException(403, "Wrong tenant topic");
      if (message.getBody() == null || message.getBody().length > 2097152)
        throw new ProtocolException(413, "Envelope too large");
      SignedMessage signed =
          Json.read(new String(message.getBody(), StandardCharsets.UTF_8), SignedMessage.class);
      if (signed == null || !Signatures.verify(signed, secrets.get(signed.principal)))
        throw new ProtocolException(401, "Invalid producer signature");
      TenantRegistry.Grant grant = registry.resolve(signed.principal);
      registry.verify(grant, tenant);
      EvidenceEvent event = Json.read(signed.body, EvidenceEvent.class);
      registry.verify(grant, event.tenantId);
      registry.verifyApp(tenant, event.appId);
      if (!Objects.equals(message.getKeys(), event.eventId))
        throw new ProtocolException(422, "Event key mismatch");
      try (TenantRegistry.Permit permit = registry.enter(grant)) {
        resources.service(tenant).submitEvidence(grant.principal, event);
      }
    }
  }
}
