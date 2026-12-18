package io.reconcile.grpc.server;

import static org.junit.Assert.*;

import org.junit.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/** 安装服务端 jar 但未启用时，不要求数据库/密钥，也不创建协议监听器。 */
public class DisabledIngressTest {
  @Test
  public void disabledCreatesNoListener() {
    try (AnnotationConfigApplicationContext c = new AnnotationConfigApplicationContext()) {
      c.register(GrpcEvidenceServerConfiguration.class);
      c.refresh();
      assertTrue(c.getBeansOfType(io.reconcile.grpc.GrpcEvidenceServer.class).isEmpty());
      assertTrue(c.getBeansOfType(io.reconcile.rpc.EvidenceRpc.class).isEmpty());
    }
  }
}
