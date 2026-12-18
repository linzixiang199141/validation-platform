package io.reconcile.discovery.spring;

import static org.junit.Assert.*;

import com.sun.net.httpserver.*;
import io.reconcile.discovery.*;
import java.net.*;
import java.util.*;
import org.junit.Test;
import org.springframework.context.annotation.*;

/** 实际普通 Spring 容器验证监听、注册、摘除、关闭的顺序，不依赖 Boot 启动。 */
public class RegistrationLifecycleTest {
  static final List<String> events = Collections.synchronizedList(new ArrayList<>());
  static String registryAddress;

  public static class Listener implements AutoCloseable {
    ServerSocket socket;

    public void start() throws Exception {
      socket = new ServerSocket(0);
      events.add("listen");
    }

    public void close() throws Exception {
      events.add("close");
      socket.close();
    }
  }

  @Configuration
  public static class Config {
    @Bean(initMethod = "start", destroyMethod = "close")
    public Listener listener() {
      return new Listener();
    }

    @Bean(initMethod = "start", destroyMethod = "close")
    public IngressRegistration registration(Listener listener) throws Exception {
      DiscoveryOptions o = new DiscoveryOptions();
      o.setMode(DiscoveryMode.REGISTRY);
      o.setType(RegistryType.CONSUL);
      o.setServerAddress(registryAddress);
      return new IngressRegistration(
          o, TransportProtocol.THRIFT, "127.0.0.1", listener.socket.getLocalPort(), "alias");
    }
  }

  @Test
  public void lifecycleOrdering() throws Exception {
    events.clear();
    HttpServer registry = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    registry.createContext(
        "/",
        x -> {
          String p = x.getRequestURI().getPath();
          if (p.endsWith("/register")) events.add("register");
          if (p.contains("/deregister/")) events.add("deregister");
          x.sendResponseHeaders(200, -1);
          x.close();
        });
    registry.start();
    registryAddress = "http://127.0.0.1:" + registry.getAddress().getPort();
    try (AnnotationConfigApplicationContext c =
        new AnnotationConfigApplicationContext(Config.class)) {
      assertEquals(Arrays.asList("listen", "register"), events);
    } finally {
      registry.stop(0);
    }
    assertEquals(Arrays.asList("listen", "register", "deregister", "close"), events);
  }

  @Test
  public void invalidCombinationRejectedBeforeRegistration() {
    DiscoveryOptions o = new DiscoveryOptions();
    o.setMode(DiscoveryMode.REGISTRY);
    o.setType(RegistryType.TARS);
    o.setServerAddress("unused");
    try {
      DiscoveryBindings.validateServer(o, TransportProtocol.GRPC, "127.0.0.1", 9091);
      fail();
    } catch (IllegalArgumentException expected) {
      assertTrue(expected.getMessage().contains("Unsupported"));
    }
  }
}
