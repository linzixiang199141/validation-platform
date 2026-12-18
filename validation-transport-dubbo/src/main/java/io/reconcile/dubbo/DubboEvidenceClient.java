package io.reconcile.dubbo;

import io.reconcile.rpc.EvidenceRpc;
import org.apache.dubbo.config.*;

/** Dubbo 直连/注册中心客户端，SDK 上层负责重试；关闭 Bean 时销毁引用。 */
public final class DubboEvidenceClient implements EvidenceRpc, AutoCloseable {
  /** 此客户端独占的服务引用。 */
  private final ReferenceConfig<EvidenceRpc> reference;
  /** 线程安全的 Dubbo 代理。 */
  private final EvidenceRpc proxy;
  /** 仅直连工厂持有的独立应用作用域。 */
  private org.apache.dubbo.rpc.model.ApplicationModel ownedModel;
  /** 使用已有 reference 支持注册中心、group 等定制，由本对象负责销毁。 */
  public DubboEvidenceClient(ReferenceConfig<EvidenceRpc> reference) {
    this.reference = reference;
    this.proxy = reference.get();
  }
  /** 直连工厂；没有注册中心时依然可部署。 */
  public static DubboEvidenceClient connect(String url, String group, int timeout) {
    org.apache.dubbo.rpc.model.ApplicationModel model =
        org.apache.dubbo.rpc.model.FrameworkModel.defaultModel().newApplication();
    ReferenceConfig<EvidenceRpc> r = new ReferenceConfig<>(model.getDefaultModule());
    ApplicationConfig app = new ApplicationConfig("reconcile-client");
    app.setQosEnable(false);
    app.setEnableFileCache(false);
    app.setMetadataServiceProtocol("injvm");
    r.setApplication(app);
    r.setInterface(EvidenceRpc.class);
    r.setUrl(url);
    r.setParameters(java.util.Collections.singletonMap("reconnect", "false"));
    r.setGroup(group);
    r.setTimeout(timeout);
    r.setRetries(0);
    r.setCheck(true);
    r.setInjvm(false);
    try {
      DubboEvidenceClient client = new DubboEvidenceClient(r);
      client.ownedModel = model;
      return client;
    } catch (RuntimeException e) {
      model.destroy();
      throw e;
    }
  }
  /** 单次请求返回应用层回执。 */
  public String submit(String envelope) {
    return proxy.submit(envelope);
  }
  /** 释放此引用，其他业务 Dubbo 引用不受影响。 */
  public void close() {
    reference.destroy();
    if (ownedModel != null) ownedModel.destroy();
  }
}
