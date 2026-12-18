package io.reconcile.distribution;

import static org.junit.Assert.*;

import io.reconcile.server.ServerApplication;
import java.util.*;
import org.junit.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;

/** 对实际发行依赖集合启动服务，验证多个框架共存及默认关闭协议入口。 */
public class DistributionTest {
  /** 每个测试独立 H2 和随机 HTTP 端口；不触碰既有 MySQL。 */
  private ServletWebServerApplicationContext start(String... extra) {
    List<String> args =
        new ArrayList<>(
            Arrays.asList(
                "--validation.server.tokens.admin=distribution-admin-token-test",
                "--server.port=0",
                "--server.address=127.0.0.1",
                "--spring.main.banner-mode=off",
                "--validation.server.jdbc-url=jdbc:h2:mem:"
                    + UUID.randomUUID()
                    + ";DB_CLOSE_DELAY=-1",
                "--validation.server.initialize-schema=true",
                "--validation.server.schema=/schema.sql",
                "--validation.server.db-user=sa",
                "--validation.server.db-password="));
    Collections.addAll(args, extra);
    return (ServletWebServerApplicationContext)
        new SpringApplicationBuilder(ServerApplication.class).run(args.toArray(new String[0]));
  }
  /** 包含适配 jar 也不应自动监听，基础 HTTP 保持可用。 */
  @Test
  public void optionalTransportsStayDisabled() {
    try (ServletWebServerApplicationContext c = start()) {
      for (String p : Arrays.asList("dubbo", "grpc", "thrift", "sofa", "brpc", "tars"))
        assertFalse(p, c.containsBean(p + "EvidenceServer"));
      assertFalse(c.containsBean("platformEvidenceRpc"));
      assertFalse(c.containsBean("platformRocketMqProducer"));
      assertTrue(c.getWebServer().getPort() > 0);
      try {
        java.net.HttpURLConnection request =
            (java.net.HttpURLConnection)
                new java.net.URL(
                        "http://127.0.0.1:"
                            + c.getWebServer().getPort()
                            + "/studio/docs/transports-tenancy.html")
                    .openConnection();
        try {
          assertEquals(200, request.getResponseCode());
        } finally {
          request.disconnect();
        }
      } catch (java.io.IOException e) {
        throw new AssertionError(e);
      }
    }
  }
  /** 带 grpc profile 构建时，实际启用监听器且共享签名入口自动装配。 */
  @Test
  public void grpcProfileCanExplicitlyEnableListener() throws Exception {
    try {
      Class.forName("io.reconcile.grpc.GrpcEvidenceServer");
    } catch (ClassNotFoundException absent) {
      return;
    }
    try (ServletWebServerApplicationContext c =
        start(
            "--validation.server.ingress.grpc.enabled=true",
            "--validation.server.ingress.grpc.port=0",
            "--validation.server.rpc.secrets.source=distribution-test-secret")) {
      Object server = c.getBean("grpcEvidenceServer");
      int port = (Integer) server.getClass().getMethod("port").invoke(server);
      assertTrue(port > 0);
      assertTrue(c.containsBean("platformEvidenceRpc"));
      try (java.net.Socket socket = new java.net.Socket("127.0.0.1", port)) {
        assertTrue(socket.isConnected());
      }
    }
  }

  /** 服务端实际启用 Thrift 后注册；退出容器时执行注销。 */
  @Test
  public void thriftServerRegistersAndDeregisters() throws Exception {
    try {
      Class.forName("io.reconcile.thrift.ThriftEvidenceServer");
      Class.forName("io.reconcile.discovery.consul.ConsulRegistryProvider");
    } catch (ClassNotFoundException absent) {
      return;
    }
    java.util.concurrent.atomic.AtomicInteger
        registrations = new java.util.concurrent.atomic.AtomicInteger(),
        removals = new java.util.concurrent.atomic.AtomicInteger();
    java.util.concurrent.atomic.AtomicReference<Throwable> failure =
        new java.util.concurrent.atomic.AtomicReference<>();
    int port;
    try (java.net.ServerSocket free = new java.net.ServerSocket(0)) {
      port = free.getLocalPort();
    }
    final int listenerPort = port;
    com.sun.net.httpserver.HttpServer registry =
        com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
    registry.createContext(
        "/",
        x -> {
          try {
            String path = x.getRequestURI().getPath();
            if (path.endsWith("/register")) {
              try (java.net.Socket socket = new java.net.Socket("127.0.0.1", listenerPort)) {
                assertTrue(socket.isConnected());
              }
              registrations.incrementAndGet();
            }
            if (path.contains("/deregister/")) removals.incrementAndGet();
            x.sendResponseHeaders(200, -1);
          } catch (Throwable t) {
            failure.set(t);
            x.sendResponseHeaders(500, -1);
          } finally {
            x.close();
          }
        });
    registry.start();
    try {
      try (ServletWebServerApplicationContext c =
          start(
              "--validation.server.ingress.thrift.enabled=true",
              "--validation.server.ingress.thrift.port=" + port,
              "--validation.server.rpc.secrets.source=distribution-test-secret",
              "--validation.server.ingress.thrift.discovery.mode=REGISTRY",
              "--validation.server.ingress.thrift.discovery.type=CONSUL",
              "--validation.server.ingress.thrift.discovery.server-address=http://127.0.0.1:"
                  + registry.getAddress().getPort())) {
        assertEquals(1, registrations.get());
        assertNotNull(c.getBean("thriftRegistration"));
      }
      assertEquals(1, removals.get());
      if (failure.get() != null) throw new AssertionError(failure.get());
    } finally {
      registry.stop(0);
    }
  }
  /** 即使全部协议依赖存在，也不能让不支持的注册组合启动监听。 */
  @Test
  public void unsupportedThriftRegistryAbortsBeforeBinding() throws Exception {
    try {
      Class.forName("io.reconcile.thrift.ThriftEvidenceServer");
    } catch (ClassNotFoundException absent) {
      return;
    }
    int port;
    try (java.net.ServerSocket free = new java.net.ServerSocket(0)) {
      port = free.getLocalPort();
    }
    try (ServletWebServerApplicationContext c =
        start(
            "--validation.server.ingress.thrift.enabled=true",
            "--validation.server.ingress.thrift.port=" + port,
            "--validation.server.rpc.secrets.source=distribution-test-secret",
            "--validation.server.ingress.thrift.discovery.mode=REGISTRY",
            "--validation.server.ingress.thrift.discovery.type=TARS",
            "--validation.server.ingress.thrift.discovery.server-address=unused:1234")) {
      fail("Unsupported registry started");
    } catch (Exception expected) {
      Throwable cause = expected;
      while (cause.getCause() != null) cause = cause.getCause();
      assertTrue(
          cause.getMessage(), cause.getMessage().contains("Unsupported discovery combination"));
    }
    try (java.net.ServerSocket available = new java.net.ServerSocket(port)) {
      assertEquals(port, available.getLocalPort());
    }
  }
}
