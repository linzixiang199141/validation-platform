package io.reconcile.openfeign;

import static org.junit.Assert.*;

import feign.Feign;
import io.reconcile.api.http.HttpJsonServer;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.support.Json;
import java.util.*;
import org.junit.Test;
import org.springframework.cloud.openfeign.support.SpringMvcContract;

/** 真实 HTTP 往返验证 Spring MVC 契约、认证、JSON 与非空回执。 */
public class OpenFeignTransportTest {
  @Test
  public void realHttpRoundTrip() throws Exception {
    HttpJsonServer server =
        new HttpJsonServer(
            "127.0.0.1",
            0,
            Collections.singletonMap("source", "0123456789abcdef"),
            (principal, path, body) -> {
              assertEquals("source", principal);
              assertEquals("/evidence", path);
              assertEquals("event-1", Json.read(body, EvidenceEvent.class).eventId);
              return new Receipt("case-1", "ACCEPTED");
            });
    server.start();
    try {
      PlatformEvidenceClient client =
          Feign.builder()
              .contract(new SpringMvcContract())
              .encoder((object, type, template) -> template.body(Json.write(object)))
              .decoder(
                  (response, type) ->
                      Json.read(
                          io.reconcile.api.http.HttpJsonClient.readLimited(
                              response.body().asInputStream(), 2097152),
                          Receipt.class))
              .retryer(feign.Retryer.NEVER_RETRY)
              .target(PlatformEvidenceClient.class, "http://127.0.0.1:" + server.port());
      EvidenceEvent event = new EvidenceEvent();
      event.eventId = "event-1";
      assertEquals(
          "case-1", new OpenFeignEvidenceTransport(client, "0123456789abcdef").send(event).id);
    } finally {
      server.close();
    }
  }
}
