package io.reconcile.discovery.nacos;

import com.alibaba.nacos.api.*;
import com.alibaba.nacos.api.naming.*;
import com.alibaba.nacos.api.naming.pojo.Instance;
import io.reconcile.api.support.Json;
import io.reconcile.discovery.*;
import java.util.*;

/** Nacos 官方 NamingService 适配：临时实例由 SDK 保持心跳，按服务与 group 查询健康节点。 */
public final class NacosRegistryProvider implements RegistryProvider {
  /** 声明此插件唯一负责的注册中心类型，供 ServiceLoader 精确匹配。 */
  public RegistryType type() {
    return RegistryType.NACOS;
  }

  /** 按固定服务维度创建独占注册客户端；连接失败直接传播给启动流程。 */
  public RegistryClient open(DiscoveryOptions options, TransportProtocol protocol)
      throws Exception {
    return new Client(options, protocol);
  }
  /** 每个入口独占 SDK 实例，关闭不会影响宿主使用的 Nacos。 */
  static final class Client implements RegistryClient {
    /** 当前目录独占的 Nacos 官方 NamingService。 */
    private final NamingService naming;
    /** 启动时复制的服务发现配置，防止运行中改变路由边界。 */
    private final DiscoveryOptions o;
    /** 当前协议专属的服务名，隔离不同协议的监听地址。 */
    private final String service;

    Client(DiscoveryOptions options, TransportProtocol protocol) throws Exception {
      o = options.copy();
      service = o.getServiceName() + "--" + protocol.wire().name().toLowerCase(Locale.ROOT);
      Properties p = new Properties();
      p.setProperty("serverAddr", o.getServerAddress());
      p.setProperty("namespace", "default".equals(o.getNamespace()) ? "" : o.getNamespace());
      if (DiscoverySupport.present(o.getUsername())) p.setProperty("username", o.getUsername());
      if (DiscoverySupport.present(o.getPassword())) p.setProperty("password", o.getPassword());
      p.setProperty("namingLoadCacheAtStart", "false");
      p.setProperty("namingPushEmptyProtection", "false");
      p.setProperty("namingRequestDomainMaxRetryCount", "1");
      p.setProperty("nacos.remote.client.grpc.timeout", String.valueOf(o.getTimeoutMs()));
      naming = NacosFactory.createNamingService(p);
    }
    /** 测试或宿主注入已有 NamingService 时明确把生命周期转交给本对象。 */
    Client(DiscoveryOptions options, TransportProtocol protocol, NamingService service) {
      o = options.copy();
      this.service = o.getServiceName() + "--" + protocol.wire().name().toLowerCase(Locale.ROOT);
      naming = service;
    }

    /** 转换为 Nacos 官方实例结构，并用进程 ID 区分注册生命周期。 */
    private Instance nativeInstance(ServiceInstance i) {
      Instance n = new Instance();
      n.setIp(i.host);
      n.setPort(i.port);
      n.setClusterName(i.id);
      n.setEphemeral(true);
      n.setEnabled(true);
      n.setHealthy(true);
      n.setMetadata(Collections.singletonMap("reconcile", Json.write(i)));
      return n;
    }

    /** 把当前进程实例发布到注册中心，包含协议、地址与别名，禁止包含业务凭据。 */
    public void register(ServiceInstance i) throws Exception {
      naming.registerInstance(service, o.getGroup(), nativeInstance(i));
    }

    /** 维护当前进程的注册租约或健康状态；失败抛出异常交由生命周期组件记录。 */
    public void renew(ServiceInstance i) throws Exception {
      if (!"UP".equals(naming.getServerStatus()))
        throw new IllegalStateException("Nacos unavailable");
    }

    /** 摘除当前进程对应的实例，避免影响同一服务的其他副本。 */
    public void deregister(ServiceInstance i) throws Exception {
      naming.deregisterInstance(service, o.getGroup(), nativeInstance(i));
    }

    /** 读取当前服务维度的健康实例；空列表表示无实例，查询异常表示注册中心故障。 */
    public List<ServiceInstance> discover() throws Exception {
      if (!"UP".equals(naming.getServerStatus()))
        throw new IllegalStateException("Nacos unavailable");
      List<Instance> found =
          naming.selectInstances(
              service, o.getGroup(), java.util.Collections.emptyList(), true, false);
      List<ServiceInstance> result = new ArrayList<>();
      for (Instance n : found)
        if (n.isEnabled() && n.isHealthy() && n.getMetadata().containsKey("reconcile"))
          result.add(RegistryHttp.instance(n.getMetadata().get("reconcile")));
      return result;
    }

    /** 释放本对象拥有的注册或网络资源；调用方应在 Spring Bean 销毁时执行。 */
    public void close() throws Exception {
      naming.shutDown();
    }
  }
}
