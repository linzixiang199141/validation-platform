package io.reconcile;

import org.junit.Test;

/** 显式执行 -Dtest=CrossLanguageRpcIT；需要 Python RPC extras 与 Go RPC 依赖缓存。 */
public class CrossLanguageRpcIT {
  /** Python gRPC 到真实 Java 平台，覆盖双边归组和持久化结果。 */
  @Test(timeout = 180000)
  public void pythonGrpc() throws Exception {
    new CrossLanguageContractTest().crossLanguageRoundTrip("python", "GRPC");
  }
  /** Python Thrift 到真实 Java 平台。 */
  @Test(timeout = 180000)
  public void pythonThrift() throws Exception {
    new CrossLanguageContractTest().crossLanguageRoundTrip("python", "THRIFT");
  }
  /** Go gRPC 到真实 Java 平台。 */
  @Test(timeout = 180000)
  public void goGrpc() throws Exception {
    new CrossLanguageContractTest().crossLanguageRoundTrip("go", "GRPC");
  }
  /** Go Thrift 到真实 Java 平台。 */
  @Test(timeout = 180000)
  public void goThrift() throws Exception {
    new CrossLanguageContractTest().crossLanguageRoundTrip("go", "THRIFT");
  }
}
