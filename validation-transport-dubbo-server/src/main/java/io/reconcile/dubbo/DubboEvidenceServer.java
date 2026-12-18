package io.reconcile.dubbo;

import io.reconcile.rpc.EvidenceRpc;
import org.apache.dubbo.config.*;

/** 独立 Dubbo 监听，不在构造时隐式导出服务。 */
public final class DubboEvidenceServer implements AutoCloseable {
  /** 由此 Bean 管理的提供者。 */
  private final ServiceConfig<EvidenceRpc> service;
  /** 服务独立应用作用域，避免覆盖宿主 Dubbo 配置。 */
  private final org.apache.dubbo.rpc.model.ApplicationModel model =
      org.apache.dubbo.rpc.model.FrameworkModel.defaultModel().newApplication();
  /** 绑定统一入口，group 可按部署资源组配置。 */
  public DubboEvidenceServer(EvidenceRpc endpoint, String host, int port, String group) {
    service = new ServiceConfig<>(model.getDefaultModule());
    ApplicationConfig app = new ApplicationConfig("reconcile-server");
    app.setQosEnable(false);
    app.setEnableFileCache(false);
    app.setMetadataServiceProtocol("injvm");
    service.setApplication(app);
    service.setRegistry(new RegistryConfig("N/A"));
    ProtocolConfig protocol = new ProtocolConfig("dubbo", port);
    protocol.setHost(host);
    protocol.setThreads(8);
    protocol.setQueues(128);
    service.setProtocol(protocol);
    service.setInterface(EvidenceRpc.class);
    service.setRef(endpoint);
    service.setGroup(group);
  }
  /** Spring initMethod 显式导出服务。 */
  public void start() {
    try {
      service.export();
    } catch (RuntimeException e) {
      close();
      throw e;
    }
  }
  /** 取消本服务导出。 */
  public void close() {
    service.unexport();
    model.destroy();
  }
}
