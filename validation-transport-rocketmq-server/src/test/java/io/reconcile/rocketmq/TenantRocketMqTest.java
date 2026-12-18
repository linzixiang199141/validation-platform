package io.reconcile.rocketmq;

import static org.junit.Assert.*;

import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.security.Signatures;
import io.reconcile.api.support.Json;
import io.reconcile.rocketmq.server.config.RocketMqServerOptions;
import io.reconcile.rocketmq.server.tenant.*;
import io.reconcile.server.tenant.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.apache.rocketmq.common.message.Message;
import org.junit.Test;

/** 消费入口边界测试不依赖 Broker；在访问租户服务之前拒绝越权签名和 Topic。 */
public class TenantRocketMqTest {
  private TenantProperties tenants() {
    TenantProperties p = new TenantProperties();
    for (String id : Arrays.asList("alpha", "beta")) {
      TenantDefinition d = new TenantDefinition();
      d.getPrincipals().put(id + "-source", "source");
      p.getTenants().put(id, d);
    }
    return p;
  }

  private RocketMqServerOptions options(String id) {
    RocketMqServerOptions o = new RocketMqServerOptions();
    o.setEvidenceTopic(id + "-evidence");
    o.setDispatchTopic(id + "-dispatch");
    o.setDeadlineTopic(id + "-deadline");
    o.setProducerGroup(id + "-producer");
    o.setEvidenceGroup(id + "-evidence-consumer");
    o.setScheduleGroup(id + "-schedule-consumer");
    o.setPlatformSecret(id + "-internal-secret-1234");
    o.getProducerSecrets().put(id + "-source", id + "-external-secret-1234");
    return o;
  }

  private void rejected(TenantEvidenceListener listener, Message message, int status) {
    try {
      listener.onMessage(Collections.singletonList(message));
      fail("message accepted");
    } catch (ProtocolException ex) {
      assertEquals(status, ex.status);
    }
  }

  @Test
  public void signedMessageCannotCrossTopicOrTenant() {
    TenantRegistry registry = new TenantRegistry(tenants().getTenants());
    Map<String, String> secrets = new LinkedHashMap<>();
    secrets.put("alpha-source", "alpha-external-secret-1234");
    secrets.put("beta-source", "beta-external-secret-1234");
    TenantEvidenceListener listener =
        new TenantEvidenceListener("alpha", "alpha-evidence", secrets, registry, null);
    EvidenceEvent e = new EvidenceEvent();
    e.eventId = "event";
    e.appId = "app";
    Message wrongTopic = new Message("beta-evidence", new byte[0]);
    rejected(listener, wrongTopic, 403);
    Message wrongTenant =
        new Message(
            "alpha-evidence",
            Json.write(Signatures.sign("beta-source", secrets.get("beta-source"), e))
                .getBytes(StandardCharsets.UTF_8));
    wrongTenant.setKeys(e.eventId);
    rejected(listener, wrongTenant, 403);
    e.tenantId = "beta";
    Message wrongHint =
        new Message(
            "alpha-evidence",
            Json.write(Signatures.sign("alpha-source", secrets.get("alpha-source"), e))
                .getBytes(StandardCharsets.UTF_8));
    wrongHint.setKeys(e.eventId);
    rejected(listener, wrongHint, 403);
    Message unsigned = new Message("alpha-evidence", "{}".getBytes(StandardCharsets.UTF_8));
    rejected(listener, unsigned, 401);
  }

  @Test
  public void resourcesMustBeDistinctAndComplete() {
    TenantProperties p = tenants();
    TenantRegistry registry = new TenantRegistry(p.getTenants());
    TenantRocketMqProperties mq = new TenantRocketMqProperties();
    mq.getTenants().put("alpha", options("alpha"));
    mq.getTenants().put("beta", options("beta"));
    TenantRocketMqRuntime.validate(p, mq, registry);
    mq.getTenants().get("beta").setDeadlineTopic("alpha-deadline");
    try {
      TenantRocketMqRuntime.validate(p, mq, registry);
      fail();
    } catch (IllegalArgumentException expected) {
    }
    mq.getTenants().remove("beta");
    try {
      TenantRocketMqRuntime.validate(p, mq, registry);
      fail();
    } catch (IllegalArgumentException expected) {
    }
  }
}
