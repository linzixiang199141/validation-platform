package io.reconcile.api.exception;

/** 带 HTTP/RPC 状态码的协议异常，调用方用状态区分永久拒绝与可重试故障。 */
public final class ProtocolException extends RuntimeException {
  /** 当前结果状态；规则使用 PASS/FAIL/SKIP/UNCOMPARABLE/ERROR，实例状态由平台汇总。 */
  public final int status;

  /** 构造ProtocolException，固定所需依赖和运行参数；带 HTTP/RPC 状态码的协议异常，调用方用状态区分永久拒绝与可重试故障。 */
  public ProtocolException(int status, String message) {
    super(message);
    this.status = status;
  }
}
