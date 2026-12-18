package io.reconcile.rpc.server;

import static org.junit.Assert.*;

import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.security.TenantContext;
import io.reconcile.api.support.Json;
import io.reconcile.rpc.*;
import io.reconcile.server.service.ValidationService;
import io.reconcile.server.tenant.*;
import io.reconcile.store.Database;
import java.util.*;
import org.junit.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/** 真正 Spring 入口与物理存储验证 RPC 身份映射，不跳过平台权限校验。 */
public class RpcTenantTest {
  /** 签名主体映射租户和内部来源，并在返回后清理调用线程。 */
  @Test
  public void signedIdentityBindsTenantAndRestoresThread() {
    TenantDefinition d = new TenantDefinition();
    d.getPrincipals().put("alpha-source", "source");
    d.getAppIds().add("app");
    TenantRegistry registry = new TenantRegistry(Collections.singletonMap("alpha", d));
    Database db =
        Database.driver("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
    db.initialize("/schema.sql");
    ValidationService service =
        new ValidationService(new Database(Collections.singletonMap("alpha", db)));
    ScenePlan plan = new ScenePlan();
    plan.appId = "app";
    plan.sceneId = "LIMIT";
    plan.planId = "single";
    plan.validationType = ValidationType.SINGLE_VALIDATE;
    plan.sources.put("CANDIDATE", "source");
    ExecutorSpec executor = new ExecutorSpec();
    executor.executorRef = "platform";
    executor.principal = "platform";
    executor.timeoutMs = 300000;
    plan.executors.put("platform", executor);
    CheckSpec check = new CheckSpec();
    check.checkId = "present";
    check.validatorId = "BUILTIN";
    check.executorRef = "platform";
    check.ruleType = "EXISTS";
    check.required = true;
    check.params =
        Json.tree(Collections.singletonMap("actualPath", "/results/CANDIDATE/result/allowed"));
    plan.checks.add(check);
    try (TenantContext ignored = TenantContext.open("alpha")) {
      service.registerScene("admin", plan);
    }
    try (AnnotationConfigApplicationContext c = new AnnotationConfigApplicationContext()) {
      c.getEnvironment()
          .getPropertySources()
          .addFirst(
              new org.springframework.core.env.MapPropertySource(
                  "test",
                  Collections.singletonMap(
                      "validation.server.rpc.secrets.alpha-source", "rpc-test-secret-1234")));
      c.registerBean(TenantRegistry.class, () -> registry);
      c.registerBean(ValidationService.class, () -> service);
      c.register(RpcEndpointConfiguration.class);
      c.refresh();
      RpcEvidenceTransport transport =
          new RpcEvidenceTransport(
              c.getBean(EvidenceRpc.class), "alpha-source", "rpc-test-secret-1234");
      EvidenceEvent event = new EvidenceEvent();
      event.eventId = "event";
      event.appId = "app";
      event.sceneId = "LIMIT";
      event.planId = "single";
      event.runId = "run";
      event.matchKey = "order";
      event.side = "CANDIDATE";
      event.observedAt = System.currentTimeMillis();
      event.result = Json.tree(Collections.singletonMap("allowed", true));
      Receipt receipt = transport.send(event);
      assertEquals("ACCEPTED", receipt.status);
      assertNull(TenantContext.current());
      try (TenantContext ignored = TenantContext.open("alpha")) {
        assertEquals(receipt.id, service.queryCase("source", receipt.id).caseId);
      }
      event.tenantId = "beta";
      try {
        transport.send(event);
        fail();
      } catch (ProtocolException ex) {
        assertEquals(403, ex.status);
      }
      event.tenantId = null;
      event.appId = "other-app";
      try {
        transport.send(event);
        fail();
      } catch (ProtocolException ex) {
        assertEquals(403, ex.status);
      }
      assertNull(TenantContext.current());
    }
  }
}
