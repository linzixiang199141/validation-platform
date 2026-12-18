package io.reconcile.distribution;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.reconcile.server.ServerApplication;
import io.reconcile.server.config.SpringCloudHttpRegistrationConfiguration;
import java.net.InetSocketAddress;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;

/** 原生 Consul starter 的真实 HTTP 注册、发现、注销；注册中心边界用本地协议桩替换。 */
public class SpringCloudRegistrationTest {
  /** H2 与随机端口隔离，不连接本地真实数据库或真实注册中心。 */
  private ServletWebServerApplicationContext start(String... overrides) {
    Map<String, String> p = new LinkedHashMap<>();
    p.put("spring.main.banner-mode", "off");
    p.put("server.port", "0");
    p.put("server.address", "127.0.0.1");
    p.put("spring.application.name", "reconcile-evidence");
    p.put("validation.server.tokens.admin", "cloud-test-admin-token");
    p.put("validation.server.jdbc-url", "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
    p.put("validation.server.initialize-schema", "true");
    p.put("validation.server.schema", "/schema.sql");
    p.put("validation.server.db-user", "sa");
    p.put("validation.server.db-password", "");
    for (String override : overrides) {
      int pos = override.indexOf('=');
      p.put(override.substring(0, pos), override.substring(pos + 1));
    }
    List<String> args = new ArrayList<>();
    p.forEach((k, v) -> args.add("--" + k + "=" + v));
    return (ServletWebServerApplicationContext)
        new SpringApplicationBuilder(ServerApplication.class).run(args.toArray(new String[0]));
  }
  /** 避免未选择 profile 时把缺失适配器当作集成测试通过。 */
  private void requireConsulProfile() {
    boolean present;
    try {
      Class.forName(
          "org.springframework.cloud.consul.serviceregistry.ConsulAutoServiceRegistration");
      present = true;
    } catch (ClassNotFoundException e) {
      present = false;
    }
    assumeTrue("requires spring-cloud-consul profile", present);
  }
  /** 加载 native starter 依赖本身不能让 DIRECT 服务启动注册。 */
  @Test
  public void nativeDependencyAloneDoesNotRegister() {
    requireConsulProfile();
    try (ServletWebServerApplicationContext c = start()) {
      assertFalse(c.containsBean("consulServiceRegistry"));
      assertTrue(c.containsBean("httpRegistration"));
    }
  }
  /** 监听真实服务端口后注册，使用官方 DiscoveryClient 发现，退出时注销。 */
  @Test
  public void nativeConsulRegistersDiscoversAndDeregisters() throws Exception {
    requireConsulProfile();
    ObjectMapper json = new ObjectMapper();
    AtomicReference<JsonNode> registration = new AtomicReference<>();
    AtomicInteger removals = new AtomicInteger();
    AtomicInteger heartbeats = new AtomicInteger();
    HttpServer registry = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    registry.createContext(
        "/",
        x -> {
          String path = x.getRequestURI().getPath();
          byte[] body = "{}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
          int status = 200;
          if (path.equals("/v1/agent/service/register"))
            registration.set(json.readTree(x.getRequestBody()));
          else if (path.startsWith("/v1/agent/service/deregister/")) removals.incrementAndGet();
          else if (path.startsWith("/v1/agent/check/pass/")) heartbeats.incrementAndGet();
          else if (path.equals("/v1/health/service/reconcile-evidence")) {
            JsonNode saved = registration.get();
            Map<String, Object> service = new LinkedHashMap<>();
            service.put("ID", saved.get("ID").asText());
            service.put("Service", saved.get("Name").asText());
            service.put("Address", saved.get("Address").asText());
            service.put("Port", saved.get("Port").asInt());
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("Node", Collections.singletonMap("Address", "127.0.0.1"));
            item.put("Service", service);
            item.put("Checks", Collections.emptyList());
            body = json.writeValueAsBytes(Collections.singletonList(item));
          } else status = 404;
          x.getResponseHeaders().set("Content-Type", "application/json");
          x.getResponseHeaders().set("X-Consul-Index", "1");
          x.sendResponseHeaders(status, body.length);
          x.getResponseBody().write(body);
          x.close();
        });
    registry.start();
    try {
      try (ServletWebServerApplicationContext c =
          start(
              "validation.server.ingress.http.discovery.mode=SPRING_CLOUD",
              "spring.cloud.consul.host=127.0.0.1",
              "spring.cloud.consul.port=" + registry.getAddress().getPort(),
              "spring.cloud.consul.discovery.prefer-ip-address=true",
              "spring.cloud.consul.discovery.ip-address=127.0.0.1",
              "spring.cloud.consul.discovery.instance-id=cloud-test-instance",
              "spring.cloud.consul.discovery.catalog-services-watch.enabled=false",
              "spring.cloud.consul.discovery.heartbeat.enabled=true",
              "spring.cloud.consul.discovery.heartbeat.use-actuator-health=false")) {
        assertFalse(c.containsBean("httpRegistration"));
        assertTrue(c.containsBean("springCloudHttpRegistrationGuard"));
        JsonNode saved = registration.get();
        assertNotNull(saved);
        assertEquals("reconcile-evidence", saved.get("Name").asText());
        assertEquals(c.getWebServer().getPort(), saved.get("Port").asInt());
        assertTrue(saved.get("Check").has("TTL"));
        DiscoveryClient discovery = c.getBean("consulDiscoveryClient", DiscoveryClient.class);
        assertEquals(
            c.getWebServer().getPort(),
            discovery.getInstances("reconcile-evidence").get(0).getPort());
      }
      assertEquals(1, removals.get());
    } finally {
      registry.stop(0);
    }
  }
  /** 缺少原生注册 starter、禁用注册或混入平台目录参数时明确拒绝。 */
  @Test
  public void nativeGuardRejectsMissingOrConflictingConfiguration() {
    reject("AutoServiceRegistration", Collections.emptyMap());
    reject(
        "native auto-registration enabled",
        Collections.singletonMap("spring.cloud.service-registry.auto-registration.enabled", false));
    reject(
        "remove discovery.type",
        Collections.singletonMap("validation.server.ingress.http.discovery.type", "CONSUL"));
  }
  /** 用小容器验证装配前置约束，排除网络和数据库失败产生假阳性。 */
  private void reject(String expected, Map<String, Object> extra) {
    try (AnnotationConfigApplicationContext c = new AnnotationConfigApplicationContext()) {
      Map<String, Object> p = new LinkedHashMap<>(extra);
      p.put("spring.application.name", "reconcile-evidence");
      p.put("validation.server.ingress.http.discovery.mode", "SPRING_CLOUD");
      c.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", p));
      c.register(SpringCloudHttpRegistrationConfiguration.class);
      try {
        c.refresh();
        fail("invalid native registration started");
      } catch (Exception e) {
        Throwable root = e;
        while (root.getCause() != null) root = root.getCause();
        assertTrue(root.toString(), root.getMessage().contains(expected));
      }
    }
  }
}
