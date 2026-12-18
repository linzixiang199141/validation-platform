package io.reconcile.sdk.transport;

import io.reconcile.api.http.HttpJsonClient;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.transport.BatchEvidenceTransport;
import io.reconcile.api.transport.EvidenceBatch;

/** HTTP 接入通道，单条使用 /evidence；文件批量模式使用 /evidence/batch，复用认证和超时。 */
public final class HttpEvidenceTransport implements BatchEvidenceTransport {
  /** 配置好调用超时和身份令牌的客户端。 */
  private final HttpJsonClient client;
  /** 平台 evidence 接口的路径，通常为 /evidence。 */
  private final String endpoint;
  /** 使用现有 HTTP 客户端，避免 SDK 隐式管理用户凭据。 */
  public HttpEvidenceTransport(HttpJsonClient client, String endpoint) {
    this.client = client;
    this.endpoint = endpoint;
  }
  /** 小批量入口与单条入口共用认证和超时；旧服务端请关闭 fileBuffer.batchEnabled。 */
  public EvidenceBatch.Response sendBatch(EvidenceBatch.Request request)
      throws java.io.IOException {
    EvidenceBatch.validate(request);
    return client.post(endpoint + "/batch", request, EvidenceBatch.Response.class);
  }
  /** 将事件提交到平台，返回持久化确认或抛出协议/网络异常。 */
  public Receipt send(EvidenceEvent event) throws java.io.IOException {
    return client.post(endpoint, event, Receipt.class);
  }
}
