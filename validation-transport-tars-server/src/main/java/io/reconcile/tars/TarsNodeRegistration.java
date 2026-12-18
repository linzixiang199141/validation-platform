package io.reconcile.tars;

import com.qq.tars.client.*;
import com.qq.tars.support.node.prx.*;
import io.reconcile.discovery.*;
import java.util.concurrent.*;

/** 对接已有 Tars 平台部署记录的 Node 心跳；服务记录由 Tars 平台预部署，不能用通用目录格式伪造。 */
public final class TarsNodeRegistration implements AutoCloseable {
  /** 固定的发现与生命周期参数快照。 */
  private final DiscoveryOptions options;
  /** Tars 平台已有部署记录的服务对象全名。 */
  private final String servant;
  /** Node 心跳或服务调用独占的 Tars 通信实例。 */
  private Communicator communicator;
  /** 对应 Tars 平台 Node 的远程代理。 */
  private ServerFPrx node;
  /** 此生命周期独占的后台定时执行器，关闭时释放。 */
  private ScheduledExecutorService scheduler;
  /** 最近一次刷新或心跳是否失败，用于执行故障策略。 */
  private volatile boolean failed;
  /** 验证原生部署身份，构造时不连接。 */
  public TarsNodeRegistration(DiscoveryOptions o, String servant) {
    options = o.copy();
    this.servant = servant;
    if (!DiscoverySupport.present(o.getNodeAddress())
        || !DiscoverySupport.present(o.getApplication())
        || !DiscoverySupport.present(o.getServerName())
        || !servant.startsWith(o.getApplication() + "." + o.getServerName() + "."))
      throw new IllegalArgumentException(
          "TARS registry requires pre-provisioned application/server-name/node-address and matching servant");
  }
  /** 监听成功后用当前进程 PID 向平台 Node 上报；返回失败阻止启动。 */
  public void start() {
    CommunicatorConfig c =
        new CommunicatorConfig()
            .setLocator(options.getServerAddress())
            .setConnectTimeout(options.getTimeoutMs())
            .setSyncInvokeTimeout(options.getTimeoutMs())
            .setModuleName("reconcile-node-" + java.util.UUID.randomUUID());
    try {
      communicator = CommunicatorFactory.getInstance().getCommunicator(c);
      node = communicator.stringToProxy(ServerFPrx.class, options.getNodeAddress());
      heartbeat();
      scheduler =
          Executors.newSingleThreadScheduledExecutor(
              r -> {
                Thread t = new Thread(r, "reconcile-tars-node");
                t.setDaemon(true);
                return t;
              });
      scheduler.scheduleWithFixedDelay(
          () -> {
            try {
              heartbeat();
              failed = false;
            } catch (RuntimeException e) {
              failed = true;
            }
          },
          options.getRefreshMs(),
          options.getRefreshMs(),
          TimeUnit.MILLISECONDS);
    } catch (RuntimeException e) {
      close();
      throw e;
    }
  }

  /** 向已配置的 Tars Node 同步报告当前进程存活，非零返回值视为失败。 */
  private void heartbeat() {
    int pid =
        Integer.parseInt(
            java.lang.management.ManagementFactory.getRuntimeMXBean().getName().split("@")[0]);
    if (node.keepAlive(new ServerInfo(options.getApplication(), options.getServerName(), pid, null))
        != 0) throw new IllegalStateException("Tars Node rejected heartbeat");
  }

  /** 返回最近一次平台心跳是否失败，供外部健康诊断使用。 */
  public boolean isFailed() {
    return failed;
  }
  /** Tars 服务下线由平台 Node 管理；停止心跳并释放客户端，不能删除平台部署记录。 */
  public void close() {
    if (scheduler != null) scheduler.shutdownNow();
    if (communicator != null) communicator.shutdown();
  }
}
