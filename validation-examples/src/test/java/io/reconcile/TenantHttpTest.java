package io.reconcile;

import static org.junit.Assert.*;

import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.http.HttpJsonClient;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.security.TenantContext;
import io.reconcile.api.support.Json;
import io.reconcile.examples.PlatformSingleRulesExample;
import io.reconcile.server.ServerApplication;
import java.util.*;
import org.junit.Test;

/** 真正启动 HTTP 容器，验证外部令牌、管理/上报/查询与数据库路由形成完整边界。 */
public class TenantHttpTest {
  /** 随机端口与独立内存数据库，不使用本机服务或既有 MySQL 数据。 */
  @Test
  public void authenticatedRequestsCannotCrossTenants() throws Exception {
    List<String> args =
        new ArrayList<>(
            Arrays.asList(
                "--server.port=0",
                "--server.address=127.0.0.1",
                "--spring.main.banner-mode=off",
                "--validation.server.tenancy.enabled=true"));
    for (String tenant : Arrays.asList("alpha", "beta")) {
      String prefix = "--validation.server.tenancy.tenants." + tenant + ".";
      args.add(prefix + "jdbc-url=jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
      args.add(prefix + "db-user=sa");
      args.add(prefix + "schema=/schema.sql");
      args.add(prefix + "initialize-schema=true");
      args.add(prefix + "principals." + tenant + "-admin=admin");
      args.add(prefix + "principals." + tenant + "-source=trade-source");
      args.add("--validation.server.tokens." + tenant + "-admin=" + tenant + "-admin-token-test");
      args.add("--validation.server.tokens." + tenant + "-source=" + tenant + "-source-token-test");
    }
    args.add("--validation.server.tokens.unassigned=unassigned-token-test");
    try (org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext c =
        (org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext)
            new org.springframework.boot.builder.SpringApplicationBuilder(ServerApplication.class)
                .run(args.toArray(new String[0]))) {
      String base = "http://127.0.0.1:" + c.getWebServer().getPort();
      HttpJsonClient a = new HttpJsonClient(base, "alpha-admin-token-test", 5000),
          b = new HttpJsonClient(base, "beta-admin-token-test", 5000);
      a.post("/scenes", PlatformSingleRulesExample.platformPlan(), Receipt.class);
      ScenePlan plan = PlatformSingleRulesExample.platformPlan();
      plan.evidenceTimeoutMs = 60000;
      b.post("/scenes", plan, Receipt.class);
      EvidenceEvent e = new EvidenceEvent();
      e.eventId = "same";
      e.appId = "trade-source";
      e.sceneId = "LIMIT_CHECK";
      e.planId = "limit-single";
      e.runId = "run";
      e.stage = "CALCULATION";
      e.matchKey = "order-1";
      e.side = "CANDIDATE";
      e.result = Json.tree(Collections.singletonMap("allowed", false));
      e.evidence = Json.tree(Collections.singletonMap("usedCount", 3));
      e.observedAt = System.currentTimeMillis();
      HttpJsonClient source = new HttpJsonClient(base, "alpha-source-token-test", 5000);
      Receipt receipt = source.post("/evidence", e, Receipt.class);
      assertEquals(receipt.id, a.post("/cases", receipt, CaseView.class).caseId);
      try {
        b.post("/cases", receipt, CaseView.class);
        fail("cross tenant case visible");
      } catch (ProtocolException ex) {
        assertEquals(404, ex.status);
      }
      // 原生批量同样经过认证/租户隔离，并保持逐条事务及幂等。
      io.reconcile.api.transport.EvidenceBatch.Request batch =
          new io.reconcile.api.transport.EvidenceBatch.Request();
      EvidenceEvent next = Json.copy(e, EvidenceEvent.class);
      next.eventId = "batch-next";
      next.matchKey = "order-2";
      EvidenceEvent forbidden = Json.copy(e, EvidenceEvent.class);
      forbidden.eventId = "batch-forbidden";
      forbidden.tenantId = "beta";
      EvidenceEvent skipped = Json.copy(e, EvidenceEvent.class);
      skipped.eventId = "batch-skipped";
      skipped.matchKey = "order-3";
      batch.events = Arrays.asList(e, next, forbidden, skipped);
      io.reconcile.sdk.transport.HttpEvidenceTransport batchTransport =
          new io.reconcile.sdk.transport.HttpEvidenceTransport(source, "/evidence");
      io.reconcile.api.transport.EvidenceBatch.Response response = batchTransport.sendBatch(batch);
      assertEquals(
          2, io.reconcile.api.transport.EvidenceBatch.confirmedPrefix(batch.events, response));
      assertEquals("DUPLICATE", response.items.get(0).receipt.status);
      assertEquals("ACCEPTED", response.items.get(1).receipt.status);
      assertEquals(403, response.items.get(2).errorCode.intValue());
      assertEquals(424, response.items.get(3).errorCode.intValue());
      batch.events = Arrays.asList(next, skipped);
      response = batchTransport.sendBatch(batch);
      assertEquals("DUPLICATE", response.items.get(0).receipt.status);
      assertEquals("ACCEPTED", response.items.get(1).receipt.status);
      assertEquals(
          2, io.reconcile.api.transport.EvidenceBatch.confirmedPrefix(batch.events, response));
      e.tenantId = "beta";
      try {
        source.post("/evidence", e, Receipt.class);
        fail("forged hint accepted");
      } catch (ProtocolException ex) {
        assertEquals(403, ex.status);
      }
      try {
        new HttpJsonClient(base, "unassigned-token-test", 5000).post("/metrics", null, Map.class);
        fail();
      } catch (ProtocolException ex) {
        assertEquals(403, ex.status);
      }
      java.net.HttpURLConnection connection =
          (java.net.HttpURLConnection) new java.net.URL(base + "/metrics").openConnection();
      connection.setRequestMethod("POST");
      connection.setRequestProperty("Authorization", "Bearer alpha-admin-token-test");
      connection.setRequestProperty("X-Reconcile-Tenant", "beta");
      try {
        assertEquals(403, connection.getResponseCode());
      } finally {
        connection.disconnect();
      }
      assertNull(TenantContext.current());
    }
  }
}
