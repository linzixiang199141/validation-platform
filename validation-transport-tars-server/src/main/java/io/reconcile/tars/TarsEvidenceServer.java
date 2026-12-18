package io.reconcile.tars;

import com.qq.tars.common.*;
import com.qq.tars.common.support.Endpoint;
import com.qq.tars.rpc.protocol.tars.TarsCodec;
import com.qq.tars.server.config.*;
import com.qq.tars.server.core.*;
import io.reconcile.discovery.*;
import io.reconcile.rpc.EvidenceRpc;
import java.util.*;

/** 独立 Tars 宿主适配；Tars 全局 AppContext 不允许覆盖业务已有宿主。 */
public final class TarsEvidenceServer implements AutoCloseable, AppContext {
  /** 服务对象全名。 */
  private final String objectName;
  /** 统一业务入口的反射包装。 */
  private final ServantHomeSkeleton skeleton;
  /** 本服务唯一监听器。 */
  private final ServantAdapter adapter;
  /** 此监听器拥有的工作池。 */
  private final java.util.concurrent.Executor executor;
  /** 服务处理器读取的队列/对象配置。 */
  private final ServantAdapterConfig config;
  /** 启动状态。 */
  private boolean started;
  /** 可选的原生平台 Node 生命周期。 */
  private final TarsNodeRegistration nodeRegistration;
  /** 原生平台部署身份的固定快照。 */
  private final DiscoveryOptions discovery;
  /** 构造独立服务。已有 Tars 宿主应直接注册 Handler，无需启动第二个宿主。 */
  public TarsEvidenceServer(EvidenceRpc endpoint, String host, int port, String objectName) {
    this(endpoint, host, port, objectName, new DiscoveryOptions());
  }
  /** 保留独立监听，并支持已有 Tars 平台的 Locator/Node 接入。 */
  public TarsEvidenceServer(
      EvidenceRpc endpoint, String host, int port, String objectName, DiscoveryOptions discovery) {
    DiscoverySupport.validate(TransportProtocol.TARS, discovery);
    this.discovery = discovery.copy();
    nodeRegistration =
        DiscoverySupport.nativeRegistry(discovery)
            ? new TarsNodeRegistration(discovery, objectName)
            : null;
    this.objectName = objectName;
    config =
        new ServantAdapterConfig()
            .setServant(objectName)
            .setEndpoint(Endpoint.parseString("tcp -h " + host + " -p " + port + " -t 5000"))
            .setThreads(4)
            .setQueueCap(128)
            .setQueueTimeout(3000)
            .setMaxConns(256)
            .setProtocol("tars")
            .setHandleGroup(objectName);
    skeleton =
        new ServantHomeSkeleton(
            objectName, new Handler(endpoint), TarsEvidenceService.class, TarsCodec.class, null, 0);
    skeleton.setAppContext(this);
    adapter = new ServantAdapter(config);
    executor = ServantThreadPoolManager.get(config);
  }
  /** 公开实现便于使用方已有 Tars 容器注册。 */
  public static final class Handler implements TarsEvidenceService {
    /** 已认证流程入口。 */
    private final EvidenceRpc endpoint;
    /** 注入统一入口。 */
    public Handler(EvidenceRpc endpoint) {
      this.endpoint = endpoint;
    }
    /** 转发采集并返回统一回执。 */
    public String submit(String envelope) {
      return endpoint.submit(envelope);
    }
  }
  /** 独占 Tars AppContext；若同进程已有宿主则拒绝覆盖。 */
  public synchronized void start() throws java.io.IOException {
    if (started) return;
    synchronized (AppContextManager.getInstance()) {
      if (AppContextManager.getInstance().getAppContext() != null)
        throw new IllegalStateException(
            "Existing Tars host: register Handler in that host instead");
      ConfigurationManager.getInstance()
          .setServerConfig(
              new ServerConfig()
                  .setApplication(
                      nodeRegistration == null ? "Reconcile" : discovery.getApplication())
                  .setServerName(nodeRegistration == null ? "Evidence" : discovery.getServerName())
                  .setCharsetName("UTF-8")
                  .setLocalIP("127.0.0.1")
                  .setLogRate(0)
                  .setServantAdapterConfMap(
                      new LinkedHashMap<String, ServantAdapterConfig>() {
                        {
                          put(objectName, config);
                        }
                      }));
      AppContextManager.getInstance().setAppContext(this);
      try {
        com.qq.tars.rpc.protocol.tars.support.AnalystManager.getInstance()
            .registry("ROOT", TarsEvidenceService.class, objectName);
        adapter.bind(skeleton);
        if (nodeRegistration != null) nodeRegistration.start();
        started = true;
      } catch (Exception e) {
        AppContextManager.getInstance().setAppContext(null);
        close();
        throw new java.io.IOException("Tars start failed", e);
      }
    }
  }
  /** 服务名称。 */
  public String name() {
    return objectName;
  }
  /** 仅允许访问已注册对象。 */
  public ServantHomeSkeleton getCapHomeSkeleton(String name) {
    return objectName.equals(name)
            || objectName.substring(objectName.lastIndexOf('.') + 1).equals(name)
        ? skeleton
        : null;
  }
  /** 认证在公共入口执行，不注册额外平台全局 filter。 */
  public List<Filter> getFilters(FilterKind kind) {
    return Collections.emptyList();
  }
  /** 独立宿主不支持运行时增加过滤器。 */
  public void addFilter(FilterKind kind, Filter filter) {
    throw new UnsupportedOperationException("Configure endpoint authentication");
  }
  /** AppContext 初始化由显式 start 完成。 */
  public void init() {}
  /** 宿主停止委托生命周期。 */
  public void stop() {
    close();
  }
  /** 释放监听和自有线程池，不操作其他 Tars communicator。 */
  public synchronized void close() {
    if (nodeRegistration != null) nodeRegistration.close();
    adapter.stop();
    if (executor instanceof java.util.concurrent.ExecutorService)
      ((java.util.concurrent.ExecutorService) executor).shutdownNow();
    if (AppContextManager.getInstance().getAppContext() == this)
      AppContextManager.getInstance().setAppContext(null);
    started = false;
  }
}
