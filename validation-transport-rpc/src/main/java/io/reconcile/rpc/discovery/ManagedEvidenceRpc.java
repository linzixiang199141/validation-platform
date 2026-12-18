package io.reconcile.rpc.discovery;

import io.reconcile.rpc.EvidenceRpc;

/** 客户端统一生命周期句柄，销毁时释放连接和注册订阅。 */
public interface ManagedEvidenceRpc extends EvidenceRpc, AutoCloseable {
  void close();
}
