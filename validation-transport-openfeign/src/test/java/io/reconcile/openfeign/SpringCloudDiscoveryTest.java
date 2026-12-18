package io.reconcile.openfeign;

import static org.junit.Assert.*;

import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.http.HttpJsonServer;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.transport.EvidenceTransport;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.cloud.client.DefaultServiceInstance;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.cloud.openfeign.*;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.*;
import org.springframework.core.env.MapPropertySource;
import org.springframework.web.bind.annotation.*;

/** 真实官方 LoadBalancer + 宿主 DiscoveryClient + HTTP socket，验证原生发现链路。 */
public class SpringCloudDiscoveryTest {
  /** 仅注册发现和标准自动装配；没有自定义 Feign 选址或 LoadBalancer 替身。 */
  @Configuration(proxyBeanMethods = false)
  @EnableAutoConfiguration
  @EnableFeignClients(clients = BusinessClient.class)
  public static class App {
    /** 模拟宿主注册中心返回的动态快照。 */
    @Bean
    public MutableDiscovery discovery() {
      return new MutableDiscovery();
    }
  }

  /** 与平台客户端共存的业务 Feign，必须继续使用自身原生配置。 */
  @FeignClient(name = "business-service", contextId = "businessClient")
  public interface BusinessClient {
    /** 复用测试服务器，仅用来验证宿主 Feign 没有被平台配置覆盖。 */
    @PostMapping("/evidence")
    Receipt submit(@RequestHeader("Authorization") String token, @RequestBody EvidenceEvent event);
  }

  /** 可替换快照的 DiscoveryClient；测试只替换注册边界，不替换负载均衡算法。 */
  public static class MutableDiscovery implements DiscoveryClient {
    /** 测试中模拟实例上线、摘除和空列表，实例对象由官方 LoadBalancer 读取。 */
    final AtomicReference<List<ServiceInstance>> nodes =
        new AtomicReference<>(Collections.emptyList());
    /** 发现实现说明，不包含任何凭据。 */
    public String description() {
      return "host discovery test";
    }
    /** 返回指定服务实例；业务与平台服务名分开处理。 */
    public List<ServiceInstance> getInstances(String id) {
      return "reconcile-evidence".equals(id) || "business-service".equals(id)
          ? nodes.get()
          : Collections.emptyList();
    }
    /** 声明当前宿主可见的服务。 */
    public List<String> getServices() {
      return Arrays.asList("reconcile-evidence", "business-service");
    }
  }

  /** 公共配置禁用缓存使实例变化测试确定；生产缓存策略仍由宿主选择。 */
  private String[] args(String... extra) {
    List<String> a =
        new ArrayList<>(
            Arrays.asList(
                "--spring.main.banner-mode=off",
                "--validation.transport.type=OPENFEIGN",
                "--validation.transport.openfeign.token=test-token-123456",
                "--validation.transport.openfeign.service-id=reconcile-evidence",
                "--validation.transport.openfeign.discovery.mode=SPRING_CLOUD",
                "--spring.cloud.loadbalancer.cache.enabled=false",
                "--spring.cloud.discovery.reactive.enabled=false"));
    Map<String, String> unique = new LinkedHashMap<>();
    for (String arg : a) unique.put(arg.substring(0, arg.indexOf('=')), arg);
    for (String arg : extra) {
      String key = arg.substring(0, arg.indexOf('='));
      if (arg.endsWith("=__REMOVE__")) unique.remove(key);
      else unique.put(key, arg);
    }
    return unique.values().toArray(new String[0]);
  }

  /** 创建带令牌校验和协议路径校验的真实 HTTP 实例。 */
  private HttpJsonServer server(String id) throws Exception {
    HttpJsonServer s =
        new HttpJsonServer(
            "127.0.0.1",
            0,
            Collections.singletonMap("source", "test-token-123456"),
            (principal, path, body) -> {
              assertEquals("source", principal);
              assertEquals("/evidence", path);
              return new Receipt(id, "ACCEPTED");
            });
    s.start();
    return s;
  }

  /** 两实例分流、摘除、空实例错误及宿主 Feign 隔离，均经过官方自动装配。 */
  @Test
  public void nativeDiscoveryBalancesRefreshesAndLeavesOtherFeignAlone() throws Exception {
    HttpJsonServer first = server("first"), second = server("second");
    try (ConfigurableApplicationContext c =
        new SpringApplicationBuilder(App.class).web(WebApplicationType.NONE).run(args())) {
      MutableDiscovery d = c.getBean(MutableDiscovery.class);
      ServiceInstance one =
          new DefaultServiceInstance("one", "reconcile-evidence", "127.0.0.1", first.port(), false);
      ServiceInstance two =
          new DefaultServiceInstance(
              "two", "reconcile-evidence", "127.0.0.1", second.port(), false);
      d.nodes.set(Arrays.asList(one, two));
      EvidenceTransport t = c.getBean(EvidenceTransport.class);
      Set<String> ids = new HashSet<>();
      for (int i = 0; i < 4; i++) ids.add(t.send(new EvidenceEvent()).id);
      assertEquals(new HashSet<>(Arrays.asList("first", "second")), ids);
      FeignContext context = c.getBean(FeignContext.class);
      assertTrue(
          context.getInstance("reconcileEvidence", feign.Client.class)
              instanceof
              org.springframework.cloud.openfeign.loadbalancer.FeignBlockingLoadBalancerClient);
      assertFalse(
          context.getInstance("reconcileEvidence", feign.Client.class)
              instanceof DiscoveryFeignClient);
      assertNotNull(
          c.getBean(BusinessClient.class)
              .submit("Bearer test-token-123456", new EvidenceEvent())
              .id);
      assertNotSame(
          context.getInstance("reconcileEvidence", feign.Client.class),
          context.getInstance("businessClient", feign.Client.class));
      d.nodes.set(Collections.singletonList(two));
      assertEquals("second", t.send(new EvidenceEvent()).id);
      d.nodes.set(Collections.emptyList());
      try {
        t.send(new EvidenceEvent());
        fail("empty discovery accepted");
      } catch (ProtocolException expected) {
        assertEquals(503, expected.status);
      }
    } finally {
      first.close();
      second.close();
    }
  }

  /** 配置式 SimpleDiscoveryClient 也使用相同标准链，可不依赖远端注册中心完成本机联调。 */
  @Test
  public void simpleDiscoveryPropertiesUseOfficialLoadBalancer() throws Exception {
    HttpJsonServer target = server("simple");
    try (ConfigurableApplicationContext c =
        new SpringApplicationBuilder(OpenFeignConfigurationTest.App.class)
            .web(WebApplicationType.NONE)
            .run(
                args(
                    "--spring.cloud.discovery.client.simple.instances.reconcile-evidence[0].uri=http://127.0.0.1:"
                        + target.port()))) {
      assertEquals("simple", c.getBean(EvidenceTransport.class).send(new EvidenceEvent()).id);
    } finally {
      target.close();
    }
  }

  /** 冲突和缺项必须在启动时明确拒绝，不能静默使用固定 URL 或平台目录。 */
  @Test
  public void conflictingModesFailAtStartup() {
    reject("conflicts with fixed url", "--validation.transport.openfeign.url=http://127.0.0.1:1");
    reject("service-id", "--validation.transport.openfeign.service-id=__REMOVE__");
    reject(
        "remove openfeign.discovery.type",
        "--validation.transport.openfeign.discovery.type=CONSUL");
    reject(
        "requires discovery and loadbalancer enabled", "--spring.cloud.loadbalancer.enabled=false");
  }

  /** 检查最终根因文字而非任意失败，避免依赖问题使测试误通过。 */
  private void reject(String message, String... extra) {
    try (ConfigurableApplicationContext c =
        new SpringApplicationBuilder(App.class).web(WebApplicationType.NONE).run(args(extra))) {
      fail("invalid mode started");
    } catch (Exception error) {
      Throwable cause = error;
      while (cause.getCause() != null) cause = cause.getCause();
      assertTrue(String.valueOf(cause), cause.getMessage().contains(message));
    }
  }

  /** 普通 Spring 5 显式加载官方配置，同样复用宿主 DiscoveryClient。 */
  @Test
  public void ordinarySpringCanImportNativeCloudConfiguration() throws Exception {
    HttpJsonServer target = server("plain-cloud");
    try (AnnotationConfigApplicationContext c = new AnnotationConfigApplicationContext()) {
      Map<String, Object> properties = new LinkedHashMap<>();
      for (String arg : args()) {
        int equals = arg.indexOf('=');
        properties.put(arg.substring(2, equals), arg.substring(equals + 1));
      }
      c.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", properties));
      MutableDiscovery d = new MutableDiscovery();
      d.nodes.set(
          Collections.singletonList(
              new DefaultServiceInstance(
                  "node", "reconcile-evidence", "127.0.0.1", target.port(), false)));
      c.getBeanFactory().registerSingleton("hostDiscoveryClient", d);
      c.register(
          org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration.class,
          org.springframework.cloud.loadbalancer.config.LoadBalancerAutoConfiguration.class,
          org.springframework.cloud.loadbalancer.config.BlockingLoadBalancerClientAutoConfiguration
              .class,
          org.springframework.cloud.openfeign.FeignAutoConfiguration.class,
          OpenFeignTransportAutoConfiguration.class);
      c.refresh();
      assertEquals("plain-cloud", c.getBean(EvidenceTransport.class).send(new EvidenceEvent()).id);
    } finally {
      target.close();
    }
  }
}
