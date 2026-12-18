package io.reconcile.discovery.etcd;

import static org.junit.Assert.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.*;
import io.reconcile.api.support.Json;
import io.reconcile.discovery.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.Test;

/** 使用真实 HTTP fixture 检验注册、健康查询、续约、注销的官方 API 请求形状。 */
public class EtcdContractTest {
  @Test
  public void registrationDiscoveryRenewalAndRemoval() throws Exception {
    ServiceInstance instance =
        new ServiceInstance(
            "process-id", "127.0.0.1", 9092, TransportProtocol.THRIFT, "alias", false);
    List<String> calls = Collections.synchronizedList(new ArrayList<>());
    java.util.concurrent.atomic.AtomicReference<Throwable> error =
        new java.util.concurrent.atomic.AtomicReference<>();
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/",
        x -> {
          try {
            String path = x.getRequestURI().getPath();
            String method = x.getRequestMethod();
            calls.add(method + " " + path);
            String body =
                io.reconcile.api.http.HttpJsonClient.readLimited(x.getRequestBody(), 100000);
            JsonNode json = body.isEmpty() ? null : Json.read(body, JsonNode.class);
            String response = "{}";
            if (path.equals("/v3/lease/grant")) {
              assertEquals("30", json.path("TTL").asText());
              response = "{\"ID\":\"123\",\"TTL\":\"30\"}";
            }
            if (path.equals("/v3/kv/put")) {
              assertEquals("123", json.path("lease").asText());
              assertTrue(
                  new String(
                          Base64.getDecoder().decode(json.path("key").asText()),
                          StandardCharsets.UTF_8)
                      .endsWith("/process-id"));
            }
            if (path.equals("/v3/kv/range"))
              response =
                  Json.write(
                      RegistryHttp.map(
                          "kvs",
                          Collections.singletonList(
                              RegistryHttp.map(
                                  "value",
                                  Base64.getEncoder()
                                      .encodeToString(
                                          Json.write(instance)
                                              .getBytes(StandardCharsets.UTF_8))))));
            ;
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("Content-Type", "application/json");
            x.sendResponseHeaders(200, bytes.length);
            x.getResponseBody().write(bytes);
          } catch (Throwable t) {
            error.set(t);
            x.sendResponseHeaders(500, -1);
          } finally {
            x.close();
          }
        });
    server.start();
    DiscoveryOptions o = new DiscoveryOptions();
    o.setMode(DiscoveryMode.REGISTRY);
    o.setType(RegistryType.ETCD);
    o.setServerAddress("http://127.0.0.1:" + server.getAddress().getPort());
    try (RegistryClient c = new EtcdRegistryProvider().open(o, TransportProtocol.THRIFT)) {
      c.register(instance);
      assertEquals("process-id", c.discover().get(0).id);
      c.renew(instance);
      c.deregister(instance);
    } finally {
      server.stop(0);
    }
    if (error.get() != null) throw new AssertionError(error.get());
    assertTrue(calls.size() >= 4);
  }
}
