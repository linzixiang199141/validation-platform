package io.reconcile;

import static org.junit.Assert.*;

import com.fasterxml.jackson.databind.JsonNode;
import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.http.HttpJsonClient;
import io.reconcile.api.model.Models.*;
import io.reconcile.remotecompat.LimitExample;
import io.reconcile.server.gateway.PlatformHttpServer;
import io.reconcile.server.service.ValidationService;
import java.util.*;
import org.junit.Test;

public class QueryContractTest {
  @Test
  public void outcomePagesPreserveTransitionsWithoutDuplicatingAcceptedReports() {
    ValidationService service = new ValidationService(PlatformTest.database());
    service.registerScene("admin", LimitExample.plan("unused"));
    EvidenceEvent evidence = LimitExample.evidence("outcome-pagination", "REJECT");
    String id = service.submitEvidence(evidence.appId, evidence).id;
    CaseView cv = service.queryCase(evidence.appId, id);
    for (TaskState state : cv.tasks.values()) {
      ValidationReport report = ValidationReport.forTask(state.task);
      for (CheckSpec check : state.task.checks) {
        report.checks.add(CheckResult.of(check.checkId, CheckStatus.PASS, "OK"));
      }
      service.reportValidation(state.task.principal, report);
      service.reportValidation(state.task.principal, report);
    }
    List<String> statuses = new ArrayList<>();
    long cursor = 0;
    long sequence = 0;
    while (true) {
      List<JsonNode> page = service.outcomes("admin", cursor, 1);
      if (page.isEmpty()) break;
      JsonNode event = page.get(0);
      assertTrue(event.path("cursor").asLong() > cursor);
      cursor = event.path("cursor").asLong();
      JsonNode outcome = event.path("outcome");
      assertEquals(id, outcome.path("caseId").asText());
      assertEquals(++sequence, outcome.path("eventSeq").asLong());
      statuses.add(outcome.path("status").asText());
    }
    assertEquals(Arrays.asList("WAIT", "WAIT", "PASS"), statuses);
  }

  @Test
  public void rpcRejectsUnknownCredentialsAndNonAdminStatistics() throws Exception {
    ValidationService service = new ValidationService(PlatformTest.database());
    Map<String, String> tokens = new HashMap<>();
    tokens.put("admin", "admin-query-test-token");
    tokens.put("trade-source", "app-query-test-token");
    try (PlatformHttpServer server = new PlatformHttpServer("127.0.0.1", 0, tokens, service)) {
      server.start();
      String url = "http://127.0.0.1:" + server.port();
      HttpJsonClient unknown = new HttpJsonClient(url, "unknown-query-token", 2000);
      HttpJsonClient app = new HttpJsonClient(url, tokens.get("trade-source"), 2000);
      HttpJsonClient admin = new HttpJsonClient(url, tokens.get("admin"), 2000);
      try {
        unknown.post("/metrics", Collections.emptyMap(), JsonNode.class);
        fail("Unknown credentials must be rejected");
      } catch (ProtocolException e) {
        assertEquals(401, e.status);
      }
      try {
        app.post("/outcomes", new OutcomeQuery(), JsonNode.class);
        fail("Application must not read all applications' outcomes");
      } catch (ProtocolException e) {
        assertEquals(403, e.status);
      }
      assertEquals(
          0,
          admin
              .post("/metrics", Collections.emptyMap(), JsonNode.class)
              .path("validation_case")
              .asInt());
    }
  }

  @Test
  public void misspelledQueryParametersAreRejectedInsteadOfSilentlyDefaulted() throws Exception {
    ValidationService service = new ValidationService(PlatformTest.database());
    String token = "query-contract-test-token";
    try (PlatformHttpServer server =
        new PlatformHttpServer("127.0.0.1", 0, Collections.singletonMap("admin", token), service)) {
      server.start();
      HttpJsonClient client = new HttpJsonClient("http://127.0.0.1:" + server.port(), token, 2000);
      try {
        client.post("/outcomes", Collections.singletonMap("afterr", 100), JsonNode.class);
        fail("Unknown cursor field must be rejected");
      } catch (ProtocolException e) {
        assertEquals(422, e.status);
      }
    }
  }
}
