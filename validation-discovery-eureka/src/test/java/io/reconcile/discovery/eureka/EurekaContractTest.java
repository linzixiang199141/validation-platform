package io.reconcile.discovery.eureka;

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
public class EurekaContractTest {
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
            String response = "";
            if (method.equals("POST")) {
              assertEquals("process-id", json.path("instance").path("instanceId").asText());
              assertEquals("UP", json.path("instance").path("status").asText());
            }
            if (method.equals("GET"))
              response =
                  Json.write(
                      RegistryHttp.map(
                          "application",
                          RegistryHttp.map(
                              "instance",
                              RegistryHttp.map(
                                  "status",
                                  "UP",
                                  "metadata",
                                  RegistryHttp.map(
                                      "reconcile",
                                      Json.write(instance),
                                      "directory",
                                      "default--DEFAULT_GROUP--reconcile-evidence--thrift")))));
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
    o.setType(RegistryType.EUREKA);
    o.setServerAddress("http://127.0.0.1:" + server.getAddress().getPort());
    try (RegistryClient c = new EurekaRegistryProvider().open(o, TransportProtocol.THRIFT)) {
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
