package io.reconcile.brpc;

import com.baidu.brpc.client.*;
import com.google.protobuf.StringValue;
import io.reconcile.rpc.EvidenceRpc;

/** bRPC Java 客户端，复用连接池并关闭框架的多次尝试。 */
public final class BrpcEvidenceClient implements EvidenceRpc, AutoCloseable {
  /** 此客户端独占的网络资源。 */
  private final RpcClient client;
  /** 标准协议代理。 */
  private final BrpcEvidenceService proxy;
  /** address 使用 list://host:port；正式环境可通过框架 naming 扩展注册发现。 */
  public BrpcEvidenceClient(String address, int timeout) {
    if (timeout <= 0) throw new IllegalArgumentException("Positive timeout");
    RpcClientOptions options = new RpcClientOptions();
    options.setReadTimeoutMillis(timeout);
    options.setWriteTimeoutMillis(timeout);
    options.setConnectTimeoutMillis(timeout);
    options.setMaxTryTimes(1);
    options.setIoThreadNum(2);
    options.setWorkThreadNum(4);
    client = new RpcClient(address, options);
    proxy = RpcClient.getProxy(client, BrpcEvidenceService.class);
  }
  /** 单次请求。 */
  public String submit(String envelope) {
    return proxy.submit(StringValue.of(envelope)).getValue();
  }
  /** 释放此客户端资源。 */
  public void close() {
    client.stop();
  }
}
