package io.reconcile;

import static org.junit.Assert.*;

import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.security.TenantContext;
import io.reconcile.api.support.Json;
import io.reconcile.engine.operator.RuleOperatorRegistry;
import io.reconcile.examples.PlatformSingleRulesExample;
import io.reconcile.server.schedule.PlatformWorker;
import io.reconcile.server.service.*;
import io.reconcile.server.tenant.*;
import io.reconcile.store.Database;
import java.util.*;
import org.junit.Test;

/** 多租户真实数据库验证：完全相同业务键、独立规则、身份授权、后台执行和线程恢复。 */
public class TenantIsolationTest {
  /** 两租户均使用同名应用，身份、物理库和配置相互独立。 */
  static TenantProperties properties() {
    TenantProperties p = new TenantProperties();
    p.setEnabled(true);
    for (String tenant : Arrays.asList("alpha", "beta")) {
      TenantDefinition d = new TenantDefinition();
      d.setJdbcUrl("jdbc:h2:mem:" + tenant + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
      d.setDbUser("sa");
      d.setSchema("/schema.sql");
      d.setInitializeSchema(true);
      d.setIngestQps(100);
      d.setMaxConcurrent(1);
      d.getPrincipals().put(tenant + "-source", "trade-source");
      d.getPrincipals().put(tenant + "-admin", "admin");
      p.getTenants().put(tenant, d);
    }
    return p;
  }
  /** 同一个实例 ID 可安全存在不同物理租户库；各自 Worker 读取各自计划。 */
  @Test
  public void sameBusinessKeysNeverMixAndWorkersExecute() throws Exception {
    TenantProperties p = properties();
    TenantRegistry registry = new TenantRegistry(p.getTenants());
    try (TenantResources resources = new TenantResources(p)) {
      Database router = resources.routingDatabase();
      ValidationService service = new ValidationService(router);
      String alphaCase;
      try (TenantRegistry.Permit ignored = registry.enter(registry.resolve("alpha-admin"))) {
        service.registerScene("admin", PlatformSingleRulesExample.platformPlan());
      }
      try (TenantRegistry.Permit ignored = registry.enter(registry.resolve("beta-admin"))) {
        ScenePlan plan = PlatformSingleRulesExample.platformPlan();
        plan.evidenceTimeoutMs = 60000;
        service.registerScene("admin", plan);
      }
      EvidenceEvent event = new EvidenceEvent();
      event.eventId = "same-event";
      event.appId = "trade-source";
      event.sceneId = "LIMIT_CHECK";
      event.planId = "limit-single";
      event.runId = "same-run";
      event.stage = "CALCULATION";
      event.matchKey = "same-business";
      event.side = "CANDIDATE";
      event.result =
          Json.read("{\"allowed\":false}", com.fasterxml.jackson.databind.JsonNode.class);
      event.evidence =
          Json.read("{\"usedCount\":3}", com.fasterxml.jackson.databind.JsonNode.class);
      event.observedAt = System.currentTimeMillis();
      try (TenantRegistry.Permit ignored = registry.enter(registry.resolve("alpha-source"))) {
        alphaCase = service.submitEvidence("trade-source", event).id;
        assertEquals("DUPLICATE", service.submitEvidence("trade-source", event).status);
      }
      try (TenantRegistry.Permit ignored = registry.enter(registry.resolve("beta-source"))) {
        try {
          service.queryCase("trade-source", alphaCase);
          fail();
        } catch (ProtocolException expected) {
          assertEquals(404, expected.status);
        }
        assertEquals(alphaCase, service.submitEvidence("trade-source", event).id);
        assertEquals(60000, service.queryCase("trade-source", alphaCase).plan.evidenceTimeoutMs);
      }
      PlatformWorker alpha =
          resources.configureWorker("alpha", 1, new RuleOperatorRegistry(), null);
      PlatformWorker beta = resources.configureWorker("beta", 1, new RuleOperatorRegistry(), null);
      alpha.start();
      beta.start();
      long end = System.currentTimeMillis() + 5000;
      String status = "WAIT";
      while (System.currentTimeMillis() < end) {
        try (TenantContext ignored = TenantContext.open("alpha")) {
          status = service.queryCase("trade-source", alphaCase).status;
        }
        if (!"WAIT".equals(status)) break;
        Thread.sleep(20);
      }
      assertNotEquals("WAIT", status);
      assertNull(TenantContext.current());
      try {
        service.queryCase("trade-source", alphaCase);
        fail();
      } catch (ProtocolException expected) {
        assertEquals(403, expected.status);
      }
    }
  }
  /** 上下文、身份和并发隔离，不允许客户端自由选择租户。 */
  @Test
  public void authorizationQuotaAndContextRestoration() {
    TenantRegistry registry = new TenantRegistry(properties().getTenants());
    TenantRegistry.Grant a = registry.resolve("alpha-source"), b = registry.resolve("beta-source");
    try {
      registry.resolve("unknown");
      fail();
    } catch (ProtocolException e) {
      assertEquals(403, e.status);
    }
    try {
      registry.verify(a, "beta");
      fail();
    } catch (ProtocolException e) {
      assertEquals(403, e.status);
    }
    try (TenantRegistry.Permit outer = registry.enter(a)) {
      assertEquals("alpha", TenantContext.current());
      try {
        registry.enter(a);
        fail();
      } catch (ProtocolException e) {
        assertEquals(429, e.status);
      }
      try (TenantRegistry.Permit inner = registry.enter(b)) {
        assertEquals("beta", TenantContext.current());
      }
      assertEquals("alpha", TenantContext.current());
    }
    assertNull(TenantContext.current());
  }
  /** 数据库路由 Mapper 缓存不能固定第一次租户；管理列表同样隔离。 */
  @Test
  public void cachedMapperRoutesEveryInvocation() {
    TenantProperties p = properties();
    try (TenantResources resources = new TenantResources(p)) {
      Database routed = resources.routingDatabase();
      io.reconcile.store.mapper.ManagedMapper mapper =
          routed.mapper(io.reconcile.store.mapper.ManagedMapper.class);
      try (TenantContext ignored = TenantContext.open("alpha")) {
        io.reconcile.store.entity.ManagedRows.SceneRow row =
            new io.reconcile.store.entity.ManagedRows.SceneRow();
        row.sceneKey = "same-key";
        row.appId = "app";
        row.sceneId = "LIMIT";
        row.title = "Alpha scene";
        row.status = "DRAFT";
        row.draftKey = "draft";
        mapper.insert(row);
        assertEquals("Alpha scene", mapper.listScenes(null, null, null, null, 10).get(0).title);
      }
      try (TenantContext ignored = TenantContext.open("beta")) {
        assertTrue(mapper.listScenes(null, null, null, null, 10).isEmpty());
      }
      try {
        mapper.listScenes(null, null, null, null, 10);
        fail();
      } catch (ProtocolException e) {
        assertEquals(403, e.status);
      }
    }
  }
}
