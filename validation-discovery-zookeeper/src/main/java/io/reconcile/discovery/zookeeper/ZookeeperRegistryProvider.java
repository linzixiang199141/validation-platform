package io.reconcile.discovery.zookeeper;

import io.reconcile.api.support.Json;
import io.reconcile.discovery.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.apache.curator.framework.*;
import org.apache.curator.retry.ExponentialBackoffRetry;
import org.apache.zookeeper.*;

/** Curator/ZooKeeper 适配：每个进程独立临时节点，会话丢失后仅重建本进程节点。 */
public final class ZookeeperRegistryProvider implements RegistryProvider {
  /** 声明此插件唯一负责的注册中心类型，供 ServiceLoader 精确匹配。 */
  public RegistryType type() {
    return RegistryType.ZOOKEEPER;
  }

  /** 按固定服务维度创建独占注册客户端；连接失败直接传播给启动流程。 */
  public RegistryClient open(DiscoveryOptions o, TransportProtocol p) throws Exception {
    return new Client(o, p);
  }

  /** 当前注册中心的独占适配会话，实现发布、查询、续约与清理。 */
  private static final class Client implements RegistryClient {
    /** 由此对象管理生命周期的原生网络客户端。 */
    private final CuratorFramework client;
    /** ZooKeeper 中当前服务维度的根路径。 */
    private final String root;
    /** 允许缓存或返回的最大实例数，避免无界资源增长。 */
    private final int max;

    Client(DiscoveryOptions o, TransportProtocol p) throws Exception {
      root = "/reconcile/" + o.directory(p);
      max = o.getMaxInstances();
      CuratorFrameworkFactory.Builder b =
          CuratorFrameworkFactory.builder()
              .connectString(o.getServerAddress())
              .sessionTimeoutMs(o.getLeaseSeconds() * 1000)
              .connectionTimeoutMs(o.getTimeoutMs())
              .retryPolicy(new ExponentialBackoffRetry(100, 2));
      if (DiscoverySupport.present(o.getUsername())) {
        b.authorization(
            "digest", (o.getUsername() + ":" + o.getPassword()).getBytes(StandardCharsets.UTF_8));
        b.aclProvider(
            new org.apache.curator.framework.api.ACLProvider() {
              public java.util.List<org.apache.zookeeper.data.ACL> getDefaultAcl() {
                return ZooDefs.Ids.CREATOR_ALL_ACL;
              }

              public java.util.List<org.apache.zookeeper.data.ACL> getAclForPath(String path) {
                return getDefaultAcl();
              }
            });
      }
      client = b.build();
      client.start();
      if (!client.blockUntilConnected(o.getTimeoutMs(), TimeUnit.MILLISECONDS)) {
        client.close();
        throw new IllegalStateException("ZooKeeper connection timeout");
      }
    }

    /** 生成当前实例在注册目录中的唯一节点路径。 */
    private String path(ServiceInstance i) {
      return root + "/" + i.id;
    }

    /** 把当前进程实例发布到注册中心，包含协议、地址与别名，禁止包含业务凭据。 */
    public void register(ServiceInstance i) throws Exception {
      try {
        client
            .create()
            .creatingParentsIfNeeded()
            .withMode(CreateMode.EPHEMERAL)
            .forPath(path(i), Json.write(i).getBytes(StandardCharsets.UTF_8));
      } catch (KeeperException.NodeExistsException e) {
        org.apache.zookeeper.data.Stat stat = client.checkExists().forPath(path(i));
        if (stat == null
            || stat.getEphemeralOwner()
                != client.getZookeeperClient().getZooKeeper().getSessionId())
          throw new IllegalStateException("Registry instance belongs to another session");
        client.setData().forPath(path(i), Json.write(i).getBytes(StandardCharsets.UTF_8));
      }
    }

    /** 维护当前进程的注册租约或健康状态；失败抛出异常交由生命周期组件记录。 */
    public void renew(ServiceInstance i) throws Exception {
      if (!client.getZookeeperClient().isConnected())
        throw new IllegalStateException("ZooKeeper disconnected");
      if (client.checkExists().forPath(path(i)) == null) register(i);
    }

    /** 摘除当前进程对应的实例，避免影响同一服务的其他副本。 */
    public void deregister(ServiceInstance i) throws Exception {
      try {
        client.delete().forPath(path(i));
      } catch (KeeperException.NoNodeException ignored) {
      }
    }

    /** 读取当前服务维度的健康实例；空列表表示无实例，查询异常表示注册中心故障。 */
    public List<ServiceInstance> discover() throws Exception {
      if (!client.getZookeeperClient().isConnected())
        throw new IllegalStateException("ZooKeeper disconnected");
      List<String> children;
      try {
        children = client.getChildren().forPath(root);
      } catch (KeeperException.NoNodeException e) {
        return Collections.emptyList();
      }
      if (children.size() > max)
        throw new IllegalStateException("Registry instance limit exceeded");
      List<ServiceInstance> found = new ArrayList<>();
      for (String id : children)
        try {
          found.add(
              RegistryHttp.instance(
                  new String(client.getData().forPath(root + "/" + id), StandardCharsets.UTF_8)));
        } catch (KeeperException.NoNodeException ignored) {
        }
      return found;
    }

    /** 释放本对象拥有的注册或网络资源；调用方应在 Spring Bean 销毁时执行。 */
    public void close() {
      client.close();
    }
  }
}
