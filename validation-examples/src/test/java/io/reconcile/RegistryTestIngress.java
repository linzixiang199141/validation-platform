package io.reconcile;

import com.sun.net.httpserver.HttpServer;
import io.reconcile.api.support.Json;
import io.reconcile.discovery.*;
import io.reconcile.discovery.zookeeper.ZookeeperRegistryProvider;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.apache.curator.test.TestingServer;

/** REST注册中心使用协议夹具，ZooKeeper启动真实临时服务并由现有Java适配器发布节点。 */
final class RegistryTestIngress implements AutoCloseable {
  /** 供语言SDK查询的临时注册中心地址。 */
  final String address;
  /** REST协议夹具，不伪装为已验收真实Nacos/Consul等部署。 */
  private HttpServer http;
  /** 临时HTTP执行线程，测试关闭时释放。 */
  private ExecutorService pool;
  /** 本机嵌入式ZooKeeper，仅测试，不写业务注册中心。 */
  private TestingServer zk;
  /** 真实Java发布客户端，持有临时节点会话。 */
  private RegistryClient publisher;
  /** 当前测试发布的实例。 */
  private ServiceInstance instance;

  RegistryTestIngress(String type, String protocol, int port) throws Exception {
    if (type == null) {
      address = null;
      return;
    }
    instance =
        new ServiceInstance(
            "cross-language-node",
            "127.0.0.1",
            port,
            TransportProtocol.valueOf(protocol),
            "Reconcile.Evidence.Service",
            false);
    DiscoveryOptions options = new DiscoveryOptions();
    String directory = options.directory(instance.protocol);
    String metadata = Json.write(instance);
    if ("ZOOKEEPER".equals(type)) {
      zk = new TestingServer();
      address = zk.getConnectString();
      options.setMode(DiscoveryMode.REGISTRY);
      options.setType(RegistryType.ZOOKEEPER);
      options.setServerAddress(address);
      publisher = new ZookeeperRegistryProvider().open(options, instance.protocol);
      publisher.register(instance);
      return;
    }
    http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    pool = Executors.newFixedThreadPool(2);
    http.setExecutor(pool);
    http.createContext(
        "/",
        exchange -> {
          Map<String, Object> meta = new LinkedHashMap<>();
          meta.put("reconcile", metadata);
          Object response;
          String expected;
          if ("CONSUL".equals(type)) {
            expected = "/v1/health/service/" + directory;
            response =
                Collections.singletonList(
                    Collections.singletonMap("Service", Collections.singletonMap("Meta", meta)));
          } else if ("EUREKA".equals(type)) {
            expected = "/apps/" + directory.toUpperCase(Locale.ROOT);
            meta.put("directory", directory);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("status", "UP");
            row.put("metadata", meta);
            response =
                Collections.singletonMap("application", Collections.singletonMap("instance", row));
          } else if ("ETCD".equals(type)) {
            expected = "/v3/kv/range";
            Map<String, Object> row = new LinkedHashMap<>();
            row.put(
                "key",
                Base64.getEncoder()
                    .encodeToString(
                        ("/reconcile/" + directory + "/" + instance.id)
                            .getBytes(StandardCharsets.UTF_8)));
            row.put(
                "value",
                Base64.getEncoder().encodeToString(metadata.getBytes(StandardCharsets.UTF_8)));
            response = Collections.singletonMap("kvs", Collections.singletonList(row));
          } else {
            expected = "/v1/ns/instance/list";
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("healthy", true);
            row.put("enabled", true);
            row.put("metadata", meta);
            response = Collections.singletonMap("hosts", Collections.singletonList(row));
          }
          byte[] body = Json.write(response).getBytes(StandardCharsets.UTF_8);
          int status = expected.equals(exchange.getRequestURI().getPath()) ? 200 : 404;
          exchange.getResponseHeaders().set("Content-Type", "application/json");
          exchange.sendResponseHeaders(status, body.length);
          try (java.io.OutputStream out = exchange.getResponseBody()) {
            out.write(body);
          } finally {
            exchange.close();
          }
        });
    http.start();
    address = "http://127.0.0.1:" + http.getAddress().getPort();
  }
  /** 先摘除注册实例，再关闭临时注册服务。 */
  public void close() throws Exception {
    if (publisher != null) {
      try {
        publisher.deregister(instance);
      } finally {
        publisher.close();
      }
    }
    if (zk != null) zk.close();
    if (http != null) http.stop(0);
    if (pool != null) pool.shutdownNow();
  }
}
