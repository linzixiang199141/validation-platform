package io.reconcile.rpc;
/** 跨 RPC 框架的稳定契约；字符串承载有界签名信封，禁止 Java 任意对象反序列化。 */
public interface EvidenceRpc {
  /** 处理单条上报并返回 RpcReply JSON；仅用于采集，规则始终由平台执行。 */
  String submit(String envelope);
}
