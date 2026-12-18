package io.reconcile.discovery.nacos;

import static org.junit.Assert.*;

import com.alibaba.nacos.api.naming.NamingService;
import com.alibaba.nacos.api.naming.pojo.Instance;
import io.reconcile.discovery.*;
import java.lang.reflect.Proxy;
import java.util.*;
import org.junit.Test;

/** 验证官方 SDK 调用参数、进程隔离 cluster 和关闭；不冒充真实 Nacos 集群测试。 */
public class NacosRegistryTest {
  @Test
  public void nativeSdkLifecycleAndInstanceMetadata() throws Exception {
    List<String> calls = new ArrayList<>();
    final Instance[] stored = {null};
    NamingService sdk =
        (NamingService)
            Proxy.newProxyInstance(
                NamingService.class.getClassLoader(),
                new Class[] {NamingService.class},
                (proxy, method, args) -> {
                  calls.add(method.getName());
                  if (method.getName().equals("getServerStatus")) return "UP";
                  if (method.getName().equals("registerInstance")) {
                    assertEquals("reconcile-evidence--thrift", args[0]);
                    assertEquals("DEFAULT_GROUP", args[1]);
                    stored[0] = (Instance) args[2];
                    assertEquals("process-1", stored[0].getClusterName());
                    return null;
                  }
                  if (method.getName().equals("selectInstances")) {
                    assertEquals(false, args[4]);
                    return Collections.singletonList(stored[0]);
                  }
                  return null;
                });
    DiscoveryOptions o = new DiscoveryOptions();
    o.setType(RegistryType.NACOS);
    o.setMode(DiscoveryMode.REGISTRY);
    o.setServerAddress("localhost:8848");
    ServiceInstance i =
        new ServiceInstance(
            "process-1", "127.0.0.1", 9092, TransportProtocol.THRIFT, "alias", false);
    try (RegistryClient c = new NacosRegistryProvider.Client(o, TransportProtocol.THRIFT, sdk)) {
      c.register(i);
      assertEquals(i.id, c.discover().get(0).id);
      c.renew(i);
      c.deregister(i);
    }
    assertTrue(calls.contains("shutDown"));
    assertTrue(calls.contains("deregisterInstance"));
  }
}
