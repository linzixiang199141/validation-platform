package io.reconcile.sofa;

import com.alipay.sofa.rpc.config.ConsumerConfig;
import io.reconcile.rpc.EvidenceRpc;

/** SOFARPC Bolt 客户端，使用独立 consumer 配置而非修改业务全局参数。 */
public final class SofaEvidenceClient implements EvidenceRpc, AutoCloseable {
  /** 本对象拥有的 consumer 引用。 */
  private final ConsumerConfig<EvidenceRpc> consumer;
  /** 远程服务代理。 */
  private final EvidenceRpc proxy;
  /** 允许外部配置注册中心/别名，再由本对象管理生命周期。 */
  public SofaEvidenceClient(ConsumerConfig<EvidenceRpc> consumer) {
    this.consumer = consumer;
    try {
      this.proxy = consumer.refer();
    } catch (RuntimeException e) {
      consumer.unRefer();
      throw e;
    }
  }
  /** 创建直连、无额外重试、有限超时的客户端。 */
  public static SofaEvidenceClient connect(String url, String alias, int timeout) {
    ConsumerConfig<EvidenceRpc> c = new ConsumerConfig<>();
    c.setInterfaceId(EvidenceRpc.class.getName());
    c.setProtocol("bolt");
    c.setUniqueId(alias);
    c.setDirectUrl(url);
    c.setTimeout(timeout);
    c.setRetries(0);
    c.setInJVM(false);
    return new SofaEvidenceClient(c);
  }
  /** 调用统一采集方法。 */
  public String submit(String envelope) {
    return proxy.submit(envelope);
  }
  /** 释放引用。 */
  public void close() {
    consumer.unRefer();
  }
}
