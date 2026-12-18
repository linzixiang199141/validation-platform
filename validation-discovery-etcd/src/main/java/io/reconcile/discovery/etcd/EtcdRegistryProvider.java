package io.reconcile.discovery.etcd;

import static io.reconcile.discovery.RegistryHttp.*;

import com.fasterxml.jackson.databind.JsonNode;
import io.reconcile.api.support.Json;
import io.reconcile.discovery.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** etcd v3 JSON gateway 适配；通过新租约原子重绑 key 续期，旧租约自动到期。 */
public final class EtcdRegistryProvider implements RegistryProvider {
  /** 声明此插件唯一负责的注册中心类型，供 ServiceLoader 精确匹配。 */
  public RegistryType type() {
    return RegistryType.ETCD;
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
    /** etcd 中当前服务实例的键前缀。 */
    private final String prefix;
    /** 当前进程持有的 etcd 租约 ID，注销时撤销。 */
    private String lease;

    Client(DiscoveryOptions options, TransportProtocol p) {
      o = options.copy();
      prefix = "/reconcile/" + o.directory(p) + "/";
      Map<String, String> h = new HashMap<>();
      if (DiscoverySupport.present(o.getToken())) h.put("Authorization", o.getToken());
      http = new RegistryHttp(o, h);
    }

    /** 按 etcd JSON gateway 要求编码键和值，使用 UTF-8。 */
    private String b64(String s) {
      return Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }

    /** 把当前进程实例发布到注册中心，包含协议、地址与别名，禁止包含业务凭据。 */
    public void register(ServiceInstance i) throws Exception {
      JsonNode granted =
          http.request(
              "POST", "/v3/lease/grant", map("TTL", String.valueOf(o.getLeaseSeconds())), false);
      if (granted == null || !granted.hasNonNull("ID") || "0".equals(granted.path("ID").asText()))
        throw new java.io.IOException("Invalid etcd lease");
      String next = granted.path("ID").asText();
      try {
        http.request(
            "POST",
            "/v3/kv/put",
            map("key", b64(prefix + i.id), "value", b64(Json.write(i)), "lease", next),
            false);
      } catch (Exception e) {
        try {
          http.request("POST", "/v3/lease/revoke", map("ID", next), false);
        } catch (Exception ignored) {
        }
        throw e;
      }
      String old = lease;
      lease = next;
      if (old != null)
        try {
          http.request("POST", "/v3/lease/revoke", map("ID", old), false);
        } catch (Exception ignored) {
        }
    }

    /** 维护当前进程的注册租约或健康状态；失败抛出异常交由生命周期组件记录。 */
    public void renew(ServiceInstance i) throws Exception {
      register(i);
    }

    /** 摘除当前进程对应的实例，避免影响同一服务的其他副本。 */
    public void deregister(ServiceInstance i) throws Exception {
      if (lease != null) http.request("POST", "/v3/lease/revoke", map("ID", lease), false);
      http.request("POST", "/v3/kv/deleterange", map("key", b64(prefix + i.id)), false);
    }

    /** 读取当前服务维度的健康实例；空列表表示无实例，查询异常表示注册中心故障。 */
    public List<ServiceInstance> discover() throws Exception {
      String end = prefix.substring(0, prefix.length() - 1) + "0";
      JsonNode response =
          http.request(
              "POST",
              "/v3/kv/range",
              map(
                  "key",
                  b64(prefix),
                  "range_end",
                  b64(end),
                  "limit",
                  String.valueOf(o.getMaxInstances() + 1)),
              false);
      if (response == null || response.has("error") || response.path("more").asBoolean())
        throw new java.io.IOException("Invalid or oversized etcd range");
      List<ServiceInstance> found = new ArrayList<>();
      for (JsonNode kv : response.path("kvs"))
        found.add(
            instance(
                new String(
                    Base64.getDecoder().decode(kv.path("value").asText()),
                    StandardCharsets.UTF_8)));
      return found;
    }

    /** 释放本对象拥有的注册或网络资源；调用方应在 Spring Bean 销毁时执行。 */
    public void close() {}
  }
}
