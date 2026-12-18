package io.reconcile.brpc;

import com.baidu.brpc.server.*;
import com.google.protobuf.StringValue;
import io.reconcile.rpc.EvidenceRpc;

/** bRPC 标准协议服务；独立端口及线程配置，未启用时不构造该 Bean。 */
public final class BrpcEvidenceServer implements AutoCloseable {
  /** 本服务拥有的监听器。 */
  private final RpcServer server;
  /** 构造监听器并注册真实 bRPC service。 */
  public BrpcEvidenceServer(EvidenceRpc endpoint, int port) {
    this(endpoint, "127.0.0.1", port);
  }
  /** 使用明确监听地址，避免忽略部署边界。 */
  public BrpcEvidenceServer(EvidenceRpc endpoint, String host, int port) {
    RpcServerOptions options = new RpcServerOptions();
    options.setIoThreadNum(2);
    options.setWorkThreadNum(4);
    server = new RpcServer(host, port, options);
    server.registerService(new Handler(endpoint));
  }
  /** 公开实现类便于框架反射调用。 */
  public static final class Handler implements BrpcEvidenceService {
    /** 统一认证入口。 */
    private final EvidenceRpc endpoint;
    /** 注入入口。 */
    public Handler(EvidenceRpc endpoint) {
      this.endpoint = endpoint;
    }
    /** 框架 protobuf 与平台回执之间转换。 */
    public StringValue submit(StringValue request) {
      return StringValue.of(endpoint.submit(request.getValue()));
    }
  }
  /** 开始监听。 */
  public void start() {
    try {
      server.start();
    } catch (RuntimeException e) {
      close();
      throw e;
    }
  }
  /** 释放资源。 */
  public void close() {
    server.shutdown();
  }
}
