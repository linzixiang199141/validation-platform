package io.reconcile.brpc;

import com.baidu.brpc.protocol.BrpcMeta;
import com.google.protobuf.StringValue;

/** bRPC baidu_std 契约，protobuf StringValue 的字段 1 是签名信封或回执 JSON。 */
public interface BrpcEvidenceService {
  /** 固定与 C++ protobuf service 一致的方法名。 */
  @BrpcMeta(serviceName = "reconcile.v1.Evidence", methodName = "Submit")
  StringValue submit(StringValue request);
}
