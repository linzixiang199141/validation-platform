package io.reconcile.dubbo;

import static org.junit.Assert.*;

import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.model.Models.*;
import io.reconcile.rpc.*;
import java.util.*;
import org.junit.Test;

/** 使用真实协议 socket 验证上报、身份拒绝和资源关闭。 */
public class NativeRoundTripTest {
  /** 排除 VPN 点对点地址，使用本机有效局域网接口完成真实 Dubbo 网络调用。 */
  private static String testHost() throws Exception {
    for (java.net.NetworkInterface nic :
        Collections.list(java.net.NetworkInterface.getNetworkInterfaces())) {
      if (!nic.isUp() || nic.isLoopback() || nic.isPointToPoint() || !nic.supportsMulticast())
        continue;
      for (java.net.InetAddress address : Collections.list(nic.getInetAddresses()))
        if (address instanceof java.net.Inet4Address) return address.getHostAddress();
    }
    return java.net.InetAddress.getLocalHost().getHostAddress();
  }

  @Test(timeout = 30000)
  public void signedRoundTrip() throws Exception {
    String host = testHost();
    int port;
    try (java.net.ServerSocket socket = new java.net.ServerSocket(0)) {
      port = socket.getLocalPort();
    }
    EvidenceRpc endpoint =
        new AuthenticatedEvidenceEndpoint(
            Collections.singletonMap("source", "0123456789abcdef"),
            (principal, event) -> {
              assertEquals("source", principal);
              assertEquals("e1", event.eventId);
              return new Receipt("c1", "ACCEPTED");
            });
    DubboEvidenceServer server = new DubboEvidenceServer(endpoint, host, port, "test");
    server.start();
    try {
      verifyDiscovery(host, port, "test");
      DubboEvidenceClient client =
          DubboEvidenceClient.connect("dubbo://" + host + ":" + port, "test", 3000);
      try {
        EvidenceEvent event = new EvidenceEvent();
        event.eventId = "e1";
        assertEquals(
            "c1", new RpcEvidenceTransport(client, "source", "0123456789abcdef").send(event).id);
        try {
          new RpcEvidenceTransport(client, "source", "incorrect-secret1").send(event);
          fail("bad signature accepted");
        } catch (ProtocolException expected) {
          assertEquals(401, expected.status);
        }
      } finally {
        client.close();
      }
    } finally {
      server.close();
    }
  }

  /** 公共配置入口拒绝不兼容注册中心，不能降级为直连。 */
  @Test
  public void incompatibleRegistryIsRejected() {
    io.reconcile.rpc.discovery.RpcClientOptions options =
        new io.reconcile.rpc.discovery.RpcClientOptions();
    options.getDiscovery().setMode(io.reconcile.discovery.DiscoveryMode.REGISTRY);
    options.getDiscovery().setType(io.reconcile.discovery.RegistryType.TARS);
    options.getDiscovery().setServerAddress("unused:1234");
    try {
      io.reconcile.rpc.discovery.RpcClients.connect(
          io.reconcile.discovery.TransportProtocol.DUBBO, options);
      fail("Unsupported registry accepted");
    } catch (IllegalArgumentException expected) {
      assertTrue(expected.getMessage().contains("Unsupported discovery combination"));
    } catch (Exception e) {
      throw new AssertionError(e);
    }
  }

  /** 真实 RPC socket + HTTP 注册中心 fixture，验证发现模式与直连模式共用同一协议。 */
  private void verifyDiscovery(String host, int port, String alias) throws Exception {
    io.reconcile.discovery.ServiceInstance instance =
        new io.reconcile.discovery.ServiceInstance(
            "node", host, port, io.reconcile.discovery.TransportProtocol.DUBBO, alias, false);
    com.sun.net.httpserver.HttpServer registry =
        com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
    registry.createContext(
        "/v1/health/service/",
        x -> {
          String body =
              io.reconcile.api.support.Json.write(
                  Collections.singletonList(
                      io.reconcile.discovery.RegistryHttp.map(
                          "Service",
                          io.reconcile.discovery.RegistryHttp.map(
                              "Meta",
                              io.reconcile.discovery.RegistryHttp.map(
                                  "reconcile", io.reconcile.api.support.Json.write(instance))))));
          byte[] bytes = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
          x.sendResponseHeaders(200, bytes.length);
          x.getResponseBody().write(bytes);
          x.close();
        });
    registry.start();
    try {
      io.reconcile.rpc.discovery.RpcClientOptions o =
          new io.reconcile.rpc.discovery.RpcClientOptions();
      o.setAlias(alias);
      o.getDiscovery().setMode(io.reconcile.discovery.DiscoveryMode.REGISTRY);
      o.getDiscovery().setType(io.reconcile.discovery.RegistryType.CONSUL);
      o.getDiscovery().setServerAddress("http://127.0.0.1:" + registry.getAddress().getPort());
      EvidenceEvent event = new EvidenceEvent();
      event.eventId = "e1";
      try (io.reconcile.rpc.discovery.ManagedEvidenceRpc client =
          io.reconcile.rpc.discovery.RpcClients.connect(
              io.reconcile.discovery.TransportProtocol.DUBBO, o)) {
        assertEquals(
            "c1", new RpcEvidenceTransport(client, "source", "0123456789abcdef").send(event).id);
      }
      o.setDiscovery(new io.reconcile.discovery.DiscoveryOptions());
      o.setAddress(host + ":" + port);
      try (io.reconcile.rpc.discovery.ManagedEvidenceRpc client =
          io.reconcile.rpc.discovery.RpcClients.connect(
              io.reconcile.discovery.TransportProtocol.DUBBO, o)) {
        assertEquals(
            "c1", new RpcEvidenceTransport(client, "source", "0123456789abcdef").send(event).id);
      }
    } finally {
      registry.stop(0);
    }
  }
}
