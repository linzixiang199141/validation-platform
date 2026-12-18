package io.reconcile.tars;

import com.qq.tars.client.*;
import io.reconcile.rpc.EvidenceRpc;

/** Tars 原生 Communicator 客户端，默认使用显式对象地址。 */
public final class TarsEvidenceClient implements EvidenceRpc, AutoCloseable {
  /** 调用方注入的 communicator，所有权由 owned 指定。 */
  private final Communicator communicator;
  /** 是否在 close 时关闭 communicator。 */
  private final boolean owned;
  /** Tars 对象代理。 */
  private final TarsEvidenceService proxy;
  /** 复用使用方已有 communicator 时 owned=false，避免关闭业务共享连接。 */
  public TarsEvidenceClient(Communicator communicator, String objectAddress, boolean owned) {
    this.communicator = communicator;
    this.owned = owned;
    try {
      this.proxy = communicator.stringToProxy(TarsEvidenceService.class, objectAddress);
    } catch (RuntimeException e) {
      if (owned) communicator.shutdown();
      throw e;
    }
  }
  /** 单次同步上报，超时通过 CommunicatorConfig 设置。 */
  public String submit(String envelope) {
    return proxy.submit(envelope);
  }
  /** 只释放自身拥有的资源。 */
  public void close() {
    if (owned) communicator.shutdown();
  }
}
