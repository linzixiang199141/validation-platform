package io.reconcile.discovery;

import java.util.concurrent.*;

/** 服务监听成功后的注册与续约生命周期；构造不执行网络操作。 */
public final class ServiceRegistration implements AutoCloseable {
  /** 不记录注册中心地址和认证信息。 */
  private static final java.util.logging.Logger LOG =
      java.util.logging.Logger.getLogger(ServiceRegistration.class.getName());
  /** 当前入口专用客户端。 */
  private final RegistryClient registry;
  /** 只注销本进程 ID 的不可变实例。 */
  private final ServiceInstance instance;
  /** 心跳间隔。 */
  private final int refreshMs;
  /** 注册心跳线程。 */
  private ScheduledExecutorService scheduler;
  /** 当前租约是否续约失败，供健康诊断读取。 */
  private volatile boolean renewalFailed;
  /** 生命周期状态。 */
  private boolean started, closed;
  /** 固定注册信息，资源所有权转移给本对象。 */
  public ServiceRegistration(RegistryClient registry, ServiceInstance instance, int refreshMs) {
    this.registry = registry;
    this.instance = instance.copy();
    this.refreshMs = refreshMs;
  }
  /** 启动必须注册成功；失败时清理可能已写入的记录和客户端。 */
  public synchronized void start() throws Exception {
    if (closed) throw new IllegalStateException("Registration closed");
    if (started) return;
    try {
      registry.register(instance);
      started = true;
      scheduler =
          Executors.newSingleThreadScheduledExecutor(
              r -> {
                Thread t = new Thread(r, "reconcile-registry-heartbeat");
                t.setDaemon(true);
                return t;
              });
      scheduler.scheduleWithFixedDelay(
          () -> {
            synchronized (ServiceRegistration.this) {
              if (closed) return;
              try {
                registry.renew(instance);
                renewalFailed = false;
              } catch (Exception e) {
                if (!renewalFailed) LOG.warning("Registry renewal failed; instance may expire");
                renewalFailed = true;
              }
            }
          },
          refreshMs,
          refreshMs,
          TimeUnit.MILLISECONDS);
    } catch (Exception e) {
      close();
      throw e;
    }
  }
  /** 供监控读取续约故障；不将注册成功等同于最终对账成功。 */
  public boolean isRenewalFailed() {
    return renewalFailed;
  }
  /** 先摘除服务，再释放资源；摘除失败时依靠注册中心租约过期。 */
  public synchronized void close() {
    if (closed) return;
    closed = true;
    if (scheduler != null) scheduler.shutdownNow();
    try {
      registry.deregister(instance);
    } catch (Exception ignored) {
      LOG.warning("Registry deregistration failed; waiting for lease expiry");
    } finally {
      try {
        registry.close();
      } catch (Exception ignored) {
      }
    }
  }
}
