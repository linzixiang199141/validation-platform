package io.reconcile.grpc;

import com.google.protobuf.StringValue;
import io.grpc.*;
import io.grpc.stub.ClientCalls;
import io.reconcile.rpc.EvidenceRpc;
import java.util.concurrent.TimeUnit;

/** gRPC unary 客户端，复用 channel；不建立应用级双向流。 */
public final class GrpcEvidenceClient implements EvidenceRpc, AutoCloseable {
  /** 此对象拥有的 channel。 */
  private final ManagedChannel channel;
  /** 单请求截止时间，毫秒。 */
  private final int timeout;
  /** 支持调用方配置 TLS 的 channel；close 会关闭它。 */
  public GrpcEvidenceClient(ManagedChannel channel, int timeout) {
    if (timeout <= 0) throw new IllegalArgumentException("Positive timeout");
    this.channel = channel;
    this.timeout = timeout;
  }
  /** 受截止时间保护的单次调用，禁用代理级自动重试由构造 channel 时配置。 */
  public String submit(String envelope) {
    return ClientCalls.blockingUnaryCall(
            channel,
            GrpcEvidenceProtocol.SUBMIT,
            CallOptions.DEFAULT.withDeadlineAfter(timeout, TimeUnit.MILLISECONDS),
            StringValue.of(envelope))
        .getValue();
  }
  /** 释放 channel 及其连接。 */
  public void close() {
    channel.shutdownNow();
  }
}
