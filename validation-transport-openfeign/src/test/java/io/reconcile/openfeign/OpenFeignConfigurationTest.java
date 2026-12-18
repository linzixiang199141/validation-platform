package io.reconcile.openfeign;

import static org.junit.Assert.*;

import io.reconcile.api.http.HttpJsonServer;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.transport.EvidenceTransport;
import java.util.*;
import org.junit.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.*;

/** 验证真正 Spring Cloud 自动装配及默认不启用，不只测试手动 Feign 代理。 */
public class OpenFeignConfigurationTest {
  /** 使用最小非 Web Boot 容器创建客户端。 */
  @Configuration(proxyBeanMethods = false)
  @EnableAutoConfiguration
  public static class App {}
  /** HTTP 模式不创建 Feign 客户端，也不要求 Feign 的 URL/令牌。 */
  @Test
  public void disabledDoesNotRequireConfiguration() {
    try (AnnotationConfigApplicationContext c = new AnnotationConfigApplicationContext()) {
      c.register(OpenFeignTransportAutoConfiguration.class);
      c.refresh();
      assertTrue(c.getBeansOfType(EvidenceTransport.class).isEmpty());
      assertTrue(c.getBeansOfType(PlatformEvidenceClient.class).isEmpty());
    }
  }
  /** 显式选择后可以通过自动创建的 EvidenceTransport 上报原 HTTP 服务。 */
  @Test
  public void enabledAutoConfigurationSendsEvidence() throws Exception {
    HttpJsonServer server =
        new HttpJsonServer(
            "127.0.0.1",
            0,
            Collections.singletonMap("source", "token-test-123456"),
            (principal, path, body) -> new Receipt("case", "ACCEPTED"));
    server.start();
    try (org.springframework.context.ConfigurableApplicationContext c =
        new SpringApplicationBuilder(App.class)
            .web(WebApplicationType.NONE)
            .run(
                "--spring.main.banner-mode=off",
                "--validation.transport.type=OPENFEIGN",
                "--validation.transport.openfeign.url=http://127.0.0.1:" + server.port(),
                "--validation.transport.openfeign.token=token-test-123456")) {
      assertEquals("case", c.getBean(EvidenceTransport.class).send(new EvidenceEvent()).id);
    } finally {
      server.close();
    }
  }
  /** 普通 Spring 通过显式导入 Cloud 配置创建客户端，不运行 SpringApplication。 */
  @Test
  public void ordinarySpringExplicitImportsSendEvidence() throws Exception {
    HttpJsonServer server =
        new HttpJsonServer(
            "127.0.0.1",
            0,
            Collections.singletonMap("source", "token-test-123456"),
            (principal, path, body) -> new Receipt("plain-spring", "ACCEPTED"));
    server.start();
    try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
      Map<String, Object> properties = new HashMap<>();
      properties.put("validation.transport.type", "OPENFEIGN");
      properties.put("validation.transport.openfeign.url", "http://127.0.0.1:" + server.port());
      properties.put("validation.transport.openfeign.token", "token-test-123456");
      context
          .getEnvironment()
          .getPropertySources()
          .addFirst(new org.springframework.core.env.MapPropertySource("test", properties));
      context.register(
          org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration.class,
          org.springframework.cloud.openfeign.FeignAutoConfiguration.class,
          OpenFeignTransportAutoConfiguration.class);
      context.refresh();
      assertEquals(
          "plain-spring", context.getBean(EvidenceTransport.class).send(new EvidenceEvent()).id);
    } finally {
      server.close();
    }
  }

  /** 注册模式通过目录找到真实 HTTP 平台地址，整个自动装配链不依赖固定 URL。 */
  @Test
  public void registryAutoConfigurationSendsEvidence() throws Exception {
    checkRegistry("REGISTRY");
    checkRegistry("PLATFORM_REGISTRY");
  }
  /** 新名称与旧名称走同一平台目录，防止配置升级改变协议行为。 */
  private void checkRegistry(String mode) throws Exception {
    HttpJsonServer target =
        new HttpJsonServer(
            "127.0.0.1",
            0,
            Collections.singletonMap("source", "token-test-123456"),
            (principal, path, body) -> new Receipt("registry-case", "ACCEPTED"));
    target.start();
    io.reconcile.discovery.ServiceInstance i =
        new io.reconcile.discovery.ServiceInstance(
            "http-node",
            "127.0.0.1",
            target.port(),
            io.reconcile.discovery.TransportProtocol.HTTP,
            "Reconcile.Evidence.Service",
            false);
    com.sun.net.httpserver.HttpServer registry =
        com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
    registry.createContext(
        "/",
        x -> {
          String body =
              io.reconcile.api.support.Json.write(
                  Collections.singletonList(
                      io.reconcile.discovery.RegistryHttp.map(
                          "Service",
                          io.reconcile.discovery.RegistryHttp.map(
                              "Meta",
                              io.reconcile.discovery.RegistryHttp.map(
                                  "reconcile", io.reconcile.api.support.Json.write(i))))));
          byte[] bytes = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
          x.sendResponseHeaders(200, bytes.length);
          x.getResponseBody().write(bytes);
          x.close();
        });
    registry.start();
    try (org.springframework.context.ConfigurableApplicationContext c =
        new SpringApplicationBuilder(App.class)
            .web(WebApplicationType.NONE)
            .run(
                "--spring.main.banner-mode=off",
                "--validation.transport.type=OPENFEIGN",
                "--validation.transport.openfeign.token=token-test-123456",
                "--validation.transport.openfeign.discovery.mode=" + mode,
                "--validation.transport.openfeign.discovery.type=CONSUL",
                "--validation.transport.openfeign.discovery.server-address=http://127.0.0.1:"
                    + registry.getAddress().getPort())) {
      assertEquals(
          "registry-case", c.getBean(EvidenceTransport.class).send(new EvidenceEvent()).id);
    } finally {
      registry.stop(0);
      target.close();
    }
  }
}
