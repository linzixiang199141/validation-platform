package io.reconcile.grpc;

import com.google.protobuf.StringValue;
import io.grpc.*;
import io.grpc.stub.ServerCalls;
import io.reconcile.rpc.EvidenceRpc;

/** gRPC 服务生命周期；使用调用方 builder 支持监听地址、TLS 与有界执行池。 */
public final class GrpcEvidenceServer implements AutoCloseable {
  /** 尚未启动或已启动的 server。 */
  private final Server server;
  /** 仅注册采集方法，其余平台功能继续使用原 HTTP API。 */
  public GrpcEvidenceServer(ServerBuilder<?> builder, EvidenceRpc endpoint) {
    server =
        builder
            .maxInboundMessageSize(2097152)
            .addService(
                ServerServiceDefinition.builder("reconcile.v1.Evidence")
                    .addMethod(
                        GrpcEvidenceProtocol.SUBMIT,
                        ServerCalls.asyncUnaryCall(
                            (StringValue request,
                                io.grpc.stub.StreamObserver<StringValue> observer) -> {
                              try {
                                observer.onNext(
                                    StringValue.of(endpoint.submit(request.getValue())));
                                observer.onCompleted();
                              } catch (Exception e) {
                                observer.onError(
                                    Status.UNAVAILABLE
                                        .withDescription("Platform unavailable")
                                        .asRuntimeException());
                              }
                            }))
                    .build())
            .build();
  }
  /** 显式开始监听，异常交给 Spring 中止启动。 */
  public void start() throws java.io.IOException {
    try {
      server.start();
    } catch (java.io.IOException | RuntimeException e) {
      close();
      throw e;
    }
  }
  /** 获取实际绑定端口，支持测试使用动态端口。 */
  public int port() {
    return server.getPort();
  }
  /** 停止网络资源。 */
  public void close() {
    server.shutdownNow();
  }
}
