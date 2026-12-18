package io.reconcile.discovery;
/** 注册目录中的协议标识；OPENFEIGN 与 HTTP 共用 HTTP 入口。 */
public enum TransportProtocol {
  HTTP,
  OPENFEIGN,
  DUBBO,
  GRPC,
  THRIFT,
  SOFA,
  BRPC,
  TARS;
  /** 返回真实网络协议，用于隔离不同监听端口。 */
  public TransportProtocol wire() {
    return this == OPENFEIGN ? HTTP : this;
  }
}
