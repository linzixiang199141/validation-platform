package io.reconcile.tars;

import com.qq.tars.protocol.annotation.Servant;

/** 与 evidence.tars 生成的接口一致；客户端与服务端共用此契约。 */
@Servant
public interface TarsEvidenceService {
  /** 返回统一 RpcReply JSON。 */
  String submit(String envelope);
}
