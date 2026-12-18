package io.reconcile.discovery.consul;

import static io.reconcile.discovery.RegistryHttp.*;

import com.fasterxml.jackson.databind.JsonNode;
import io.reconcile.api.support.Json;
import io.reconcile.discovery.*;
import java.util.*;

/** Consul HTTP API 适配；实例附 TTL 检查，只查询 passing 实例。 */
public final class ConsulRegistryProvider implements RegistryProvider {
  /** 声明此插件唯一负责的注册中心类型，供 ServiceLoader 精确匹配。 */
  public RegistryType type() {
    return RegistryType.CONSUL;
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
    /** 当前协议专属的服务名，隔离不同协议的监听地址。 */
    private final String service;

    Client(DiscoveryOptions options, TransportProtocol p) {
      o = options.copy();
      service = o.directory(p);
      Map<String, String> h = new HashMap<>();
      if (DiscoverySupport.present(o.getToken())) h.put("X-Consul-Token", o.getToken());
      http = new RegistryHttp(o, h);
    }

    /** 把当前进程实例发布到注册中心，包含协议、地址与别名，禁止包含业务凭据。 */
    public void register(ServiceInstance i) throws Exception {
      http.request(
          "PUT",
          "/v1/agent/service/register",
          map(
              "ID",
              i.id,
              "Name",
              service,
              "Address",
              i.host,
              "Port",
              i.port,
              "Meta",
              map("reconcile", Json.write(i)),
              "Check",
              map("TTL", o.getLeaseSeconds() + "s", "DeregisterCriticalServiceAfter", "1m")),
          false);
      http.request("PUT", "/v1/agent/check/pass/" + encode("service:" + i.id), null, false);
    }

    /** 维护当前进程的注册租约或健康状态；失败抛出异常交由生命周期组件记录。 */
    public void renew(ServiceInstance i) throws Exception {
      try {
        http.request("PUT", "/v1/agent/check/pass/" + encode("service:" + i.id), null, false);
      } catch (java.io.IOException e) {
        register(i);
      }
    }

    /** 摘除当前进程对应的实例，避免影响同一服务的其他副本。 */
    public void deregister(ServiceInstance i) throws Exception {
      http.request("PUT", "/v1/agent/service/deregister/" + encode(i.id), null, true);
    }

    /** 读取当前服务维度的健康实例；空列表表示无实例，查询异常表示注册中心故障。 */
    public List<ServiceInstance> discover() throws Exception {
      JsonNode rows =
          http.request(
              "GET", "/v1/health/service/" + encode(service) + "?passing=true", null, false);
      List<ServiceInstance> found = new ArrayList<>();
      if (rows == null || !rows.isArray()) throw new java.io.IOException("Invalid Consul response");
      for (JsonNode n : rows) {
        JsonNode meta = n.path("Service").path("Meta").get("reconcile");
        if (meta != null) found.add(instance(meta.asText()));
      }
      return found;
    }

    /** 释放本对象拥有的注册或网络资源；调用方应在 Spring Bean 销毁时执行。 */
    public void close() {}
  }
}
