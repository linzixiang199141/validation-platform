package io.reconcile.http.discovery;

import static org.junit.Assert.*;

import io.reconcile.api.http.HttpJsonServer;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.support.Json;
import io.reconcile.discovery.*;
import java.net.*;
import java.util.*;
import org.junit.Test;

/** 原生 HTTP 可选发现模块与真实平台 HTTP 入口联通。 */
public class DiscoveryHttpTest {
  @Test
  public void reportsToDiscoveredPlatform() throws Exception {
    HttpJsonServer target =
        new HttpJsonServer(
            "127.0.0.1",
            0,
            Collections.singletonMap("source", "token-test-123456"),
            (principal, path, body) -> new Receipt("http-case", "ACCEPTED"));
    target.start();
    ServiceInstance i =
        new ServiceInstance(
            "node",
            "127.0.0.1",
            target.port(),
            TransportProtocol.HTTP,
            "Reconcile.Evidence.Service",
            false);
    com.sun.net.httpserver.HttpServer registry =
        com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    registry.createContext(
        "/",
        x -> {
          byte[] bytes =
              Json.write(
                      Collections.singletonList(
                          RegistryHttp.map(
                              "Service",
                              RegistryHttp.map(
                                  "Meta", RegistryHttp.map("reconcile", Json.write(i))))))
                  .getBytes(java.nio.charset.StandardCharsets.UTF_8);
          x.sendResponseHeaders(200, bytes.length);
          x.getResponseBody().write(bytes);
          x.close();
        });
    registry.start();
    DiscoveryOptions o = new DiscoveryOptions();
    o.setMode(DiscoveryMode.REGISTRY);
    o.setType(RegistryType.CONSUL);
    o.setServerAddress("http://127.0.0.1:" + registry.getAddress().getPort());
    try (DiscoveryHttpEvidenceTransport transport =
        new DiscoveryHttpEvidenceTransport(o, "token-test-123456", 3000)) {
      assertEquals("http-case", transport.send(new EvidenceEvent()).id);
    } finally {
      registry.stop(0);
      target.close();
    }
  }
}
