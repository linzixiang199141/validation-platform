package io.reconcile.discovery;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** 有界轮询服务目录；请求线程不访问注册中心，查询失败仅在配置期限内使用旧快照。 */
public final class InstanceDirectory implements AutoCloseable {
  /** 只记录状态变化，避免故障期间刷屏或输出认证凭据。 */
  private static final java.util.logging.Logger LOG =
      java.util.logging.Logger.getLogger(InstanceDirectory.class.getName());
  /** 该目录独占的注册客户端。 */
  private final RegistryClient registry;
  /** 固定配置快照。 */
  private final DiscoveryOptions options;
  /** 期望的网络协议与资源别名。 */
  private final TransportProtocol protocol;

  /** 期望的服务分组、uniqueId 或 servant，防止连接到错误资源组。 */
  private final String alias;
  /** 地址刷新专用线程，默认后台守护线程。 */
  private final ScheduledExecutorService scheduler;
  /** 最后一次成功的不可变地址列表。 */
  private volatile List<ServiceInstance> instances = Collections.emptyList();
  /** 成功时间和最近故障采用单调时间，不受系统校时影响。 */
  private volatile long refreshedAt;

  /** 最近一次刷新或心跳是否失败，用于执行故障策略。 */
  private volatile boolean failed;
  /** 资源是否已关闭，用于禁止关闭后的调用并保证幂等释放。 */
  private volatile boolean closed;
  /** 轮询位置；溢出通过 floorMod 处理。 */
  private final AtomicInteger cursor = new AtomicInteger();
  /** 首次加载必须成功；空目录允许启动，但实际发送明确失败。 */
  public InstanceDirectory(
      RegistryClient registry, DiscoveryOptions options, TransportProtocol protocol, String alias)
      throws Exception {
    this.registry = registry;
    this.options = options.copy();
    this.protocol = protocol.wire();
    this.alias = alias;
    this.scheduler =
        Executors.newSingleThreadScheduledExecutor(
            r -> {
              Thread t = new Thread(r, "reconcile-discovery");
              t.setDaemon(true);
              return t;
            });
    try {
      refresh();
      scheduler.scheduleWithFixedDelay(
          () -> {
            try {
              refresh();
            } catch (Exception e) {
              failed = true;
            }
          },
          options.getRefreshMs(),
          options.getRefreshMs(),
          TimeUnit.MILLISECONDS);
    } catch (Exception e) {
      close();
      throw e;
    }
  }
  /** 更新地址快照；明确返回空列表时立即清空，不继续使用已下线实例。 */
  public synchronized void refresh() throws Exception {
    if (closed) return;
    try {
      List<ServiceInstance> loaded = registry.discover();
      if (loaded == null || loaded.size() > options.getMaxInstances())
        throw new IllegalStateException("Invalid registry instance count");
      List<ServiceInstance> valid = new ArrayList<>();
      Set<String> ids = new HashSet<>();
      for (ServiceInstance i : loaded) {
        i.validate();
        if (i.protocol.wire() != protocol
            || !Objects.equals(i.alias, alias)
            || i.secure != options.isSecure()) continue;
        if (!ids.add(i.id)) throw new IllegalStateException("Duplicate registry instance id");
        valid.add(i.copy());
      }
      valid.sort(Comparator.comparing(i -> i.id));
      instances = Collections.unmodifiableList(valid);
      refreshedAt = System.nanoTime();
      failed = false;
    } catch (Exception e) {
      if (!failed) LOG.warning("Registry refresh failed; bounded stale-cache policy applies");
      failed = true;
      throw e;
    }
  }
  /** 选择一个健康实例；不进行请求重试或静态地址回退。 */
  public ServiceInstance select() {
    if (closed) throw new IllegalStateException("Discovery closed");
    if (failed
        && (options.getMaxStaleMs() == 0
            || System.nanoTime() - refreshedAt
                > TimeUnit.MILLISECONDS.toNanos(options.getMaxStaleMs())))
      throw new IllegalStateException("Registry unavailable and cached instances expired");
    List<ServiceInstance> list = instances;
    if (list.isEmpty())
      throw new IllegalStateException(
          "No healthy instance for " + protocol + "/" + options.getServiceName());
    return list.get(Math.floorMod(cursor.getAndIncrement(), list.size())).copy();
  }
  /** 当前有效快照，用于淘汰已摘除的连接。 */
  public List<ServiceInstance> snapshot() {
    List<ServiceInstance> copy = new ArrayList<>();
    for (ServiceInstance i : instances) copy.add(i.copy());
    return Collections.unmodifiableList(copy);
  }
  /** 可观察状态；不暴露地址中的认证信息。 */
  public boolean isRefreshFailed() {
    return failed;
  }
  /** 停止刷新并释放独占注册客户端。 */
  public synchronized void close() {
    if (closed) return;
    closed = true;
    scheduler.shutdownNow();
    try {
      registry.close();
    } catch (Exception ignored) {
    }
    instances = Collections.emptyList();
  }
}
