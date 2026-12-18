package io.reconcile.discovery.zookeeper;

import static org.junit.Assert.*;

import io.reconcile.discovery.*;
import org.apache.curator.test.TestingServer;
import org.junit.Test;

/** 真正启动随机端口 ZooKeeper，验证两个客户端看到相同目录以及注销。 */
public class ZookeeperRegistryTest {
  @Test(timeout = 30000)
  public void separatePublisherAndSubscriber() throws Exception {
    try (TestingServer server = new TestingServer()) {
      DiscoveryOptions o = new DiscoveryOptions();
      o.setMode(DiscoveryMode.REGISTRY);
      o.setType(RegistryType.ZOOKEEPER);
      o.setServerAddress(server.getConnectString());
      try (RegistryClient publisher =
              new ZookeeperRegistryProvider().open(o, TransportProtocol.THRIFT);
          RegistryClient subscriber =
              new ZookeeperRegistryProvider().open(o, TransportProtocol.THRIFT)) {
        ServiceInstance i =
            new ServiceInstance(
                "node-1", "127.0.0.1", 9092, TransportProtocol.THRIFT, "alias", false);
        publisher.register(i);
        assertEquals("node-1", subscriber.discover().get(0).id);
        publisher.renew(i);
        publisher.deregister(i);
        assertTrue(subscriber.discover().isEmpty());
      }
    }
  }
}
