package io.reconcile.discovery.eureka;

import static io.reconcile.discovery.RegistryHttp.*;

import com.fasterxml.jackson.databind.JsonNode;
import io.reconcile.api.support.Json;
import io.reconcile.discovery.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Eureka REST 适配；应用名隔离服务维度，定时续约并只读取 UP 实例。 */
public final class EurekaRegistryProvider implements RegistryProvider {
  /** 声明此插件唯一负责的注册中心类型，供 ServiceLoader 精确匹配。 */
  public RegistryType type() {
    return RegistryType.EUREKA;
  }

  /** 按固定服务维度创建独占注册客户端；连接失败直接传播给启动流程。 */
  public RegistryClient open(DiscoveryOptions o, TransportProtocol p) {
    return new Client(o, p);
  }

  /** 当前注册中心的独占适配会话，实现发布、查询、续约与清理。 */
  private static final class Client implements RegistryClient {
    /** 独占的注册中心 HTTP 客户端，包含有限超时和部署认证配置。 */
    private final RegistryHttp http;
    /** 启动时复制的服务发现配置，防止运行中改变路由边界。 */
    private final DiscoveryOptions o;
    /** Eureka 应用名，由 namespace、group、服务名和协议组合生成。 */
    private final String app;

    Client(DiscoveryOptions options, TransportProtocol p) {
      o = options.copy();
      app = o.directory(p).toUpperCase(Locale.ROOT);
      Map<String, String> h = new HashMap<>();
      if (DiscoverySupport.present(o.getUsername()))
        h.put(
            "Authorization",
            "Basic "
                + Base64.getEncoder()
                    .encodeToString(
                        (o.getUsername() + ":" + o.getPassword())
                            .getBytes(StandardCharsets.UTF_8)));
      http = new RegistryHttp(o, h);
    }

    /** 把当前进程实例发布到注册中心，包含协议、地址与别名，禁止包含业务凭据。 */
    public void register(ServiceInstance i) throws Exception {
      http.request(
          "POST",
          "/apps/" + encode(app),
          map(
              "instance",
              map(
                  "instanceId",
                  i.id,
                  "hostName",
                  i.host,
                  "app",
                  app,
                  "ipAddr",
                  i.host,
                  "status",
                  "UP",
                  "port",
                  map("$", i.port, "@enabled", !i.secure),
                  "securePort",
                  map("$", i.port, "@enabled", i.secure),
                  "vipAddress",
                  app,
                  "secureVipAddress",
                  app,
                  "dataCenterInfo",
                  map(
                      "@class",
                      "com.netflix.appinfo.InstanceInfo$DefaultDataCenterInfo",
                      "name",
                      "MyOwn"),
                  "leaseInfo",
                  map(
                      "renewalIntervalInSecs",
                      Math.max(1, o.getRefreshMs() / 1000),
                      "durationInSecs",
                      o.getLeaseSeconds()),
                  "metadata",
                  map("reconcile", Json.write(i), "directory", o.directory(i.protocol)))),
          false);
    }

    /** 维护当前进程的注册租约或健康状态；失败抛出异常交由生命周期组件记录。 */
    public void renew(ServiceInstance i) throws Exception {
      try {
        http.request("PUT", "/apps/" + encode(app) + "/" + encode(i.id), null, false);
      } catch (java.io.IOException e) {
        register(i);
      }
    }

    /** 摘除当前进程对应的实例，避免影响同一服务的其他副本。 */
    public void deregister(ServiceInstance i) throws Exception {
      http.request("DELETE", "/apps/" + encode(app) + "/" + encode(i.id), null, true);
    }

    /** 读取当前服务维度的健康实例；空列表表示无实例，查询异常表示注册中心故障。 */
    public List<ServiceInstance> discover() throws Exception {
      JsonNode response = http.request("GET", "/apps/" + encode(app), null, true);
      List<ServiceInstance> found = new ArrayList<>();
      if (response == null) return found;
      JsonNode rows = response.path("application").path("instance");
      if (rows.isMissingNode()) throw new java.io.IOException("Invalid Eureka response");
      Iterable<JsonNode> values = rows.isArray() ? rows : Collections.singletonList(rows);
      for (JsonNode n : values)
        if ("UP".equals(n.path("status").asText())
            && o.directory(pProtocol()).equals(n.path("metadata").path("directory").asText())) {
          JsonNode payload = n.path("metadata").get("reconcile");
          if (payload != null) found.add(instance(payload.asText()));
        }
      return found;
    }

    /** 从已构建的目录标识恢复网络协议，用于精确过滤元数据。 */
    private TransportProtocol pProtocol() {
      return TransportProtocol.valueOf(app.substring(app.lastIndexOf("--") + 2));
    }

    /** 释放本对象拥有的注册或网络资源；调用方应在 Spring Bean 销毁时执行。 */
    public void close() {}
  }
}
