package io.reconcile.api.transport;

/** 可选批量能力；未实现此接口的 RPC/MQ/组合通道继续逐条发送，不修改其线协议。 */
public interface BatchEvidenceTransport extends EvidenceTransport {
  /** 一次网络调用返回逐条回执，不能跳过失败项后继续发送；调用者负责验证完整响应。 */
  EvidenceBatch.Response sendBatch(EvidenceBatch.Request request) throws Exception;
}
