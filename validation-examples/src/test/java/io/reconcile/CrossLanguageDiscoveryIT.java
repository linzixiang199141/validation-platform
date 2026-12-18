package io.reconcile;

import org.junit.Test;

/** 显式执行的五种注册目录×两种语言×两种RPC集成测试，复用平台真实结果断言。 */
public class CrossLanguageDiscoveryIT {
  /** 每种组合独立H2、RPC随机端口和注册服务，不借用宿主业务资源。 */
  private void verify(String language, String protocol) throws Exception {
    for (String registry : new String[] {"NACOS", "CONSUL", "EUREKA", "ETCD", "ZOOKEEPER"})
      new CrossLanguageContractTest().crossLanguageRoundTrip(language, protocol, registry);
  }

  @Test(timeout = 240000)
  public void pythonGrpc() throws Exception {
    verify("python", "GRPC");
  }

  @Test(timeout = 240000)
  public void pythonThrift() throws Exception {
    verify("python", "THRIFT");
  }

  @Test(timeout = 240000)
  public void goGrpc() throws Exception {
    verify("go", "GRPC");
  }

  @Test(timeout = 240000)
  public void goThrift() throws Exception {
    verify("go", "THRIFT");
  }
}
