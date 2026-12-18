package io.reconcile.rpc;

import io.reconcile.api.model.Models.Receipt;

/** 所有 RPC 协议共享的应用层回执，不依赖各框架异常序列化行为。 */
public final class RpcReply {
  /** HTTP 风格状态：200 已持久接收；401/403 拒绝；429/5xx 可由 SDK 有限重试。 */
  public int code;
  /** 不包含凭据、业务原文或堆栈的错误说明。 */
  public String message;
  /** 仅成功时存在的幂等接收回执。 */
  public Receipt receipt;
}
