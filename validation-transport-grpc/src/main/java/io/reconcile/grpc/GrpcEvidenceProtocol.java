package io.reconcile.grpc;

import com.google.protobuf.StringValue;
import io.grpc.MethodDescriptor;
import io.grpc.protobuf.ProtoUtils;

/** 标准 protobuf unary 契约，其他语言可直接由附带的 proto 生成 stub。 */
public final class GrpcEvidenceProtocol {
  /** 固定服务及方法名，升级时保持兼容。 */
  public static final MethodDescriptor<StringValue, StringValue> SUBMIT =
      MethodDescriptor.<StringValue, StringValue>newBuilder()
          .setType(MethodDescriptor.MethodType.UNARY)
          .setFullMethodName("reconcile.v1.Evidence/Submit")
          .setRequestMarshaller(ProtoUtils.marshaller(StringValue.getDefaultInstance()))
          .setResponseMarshaller(ProtoUtils.marshaller(StringValue.getDefaultInstance()))
          .build();
  /** 工具类不可实例化。 */
  private GrpcEvidenceProtocol() {}
}
