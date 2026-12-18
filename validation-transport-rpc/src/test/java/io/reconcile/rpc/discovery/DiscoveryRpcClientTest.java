package io.reconcile.rpc.discovery;

import static org.junit.Assert.*;

import io.reconcile.discovery.*;
import io.reconcile.rpc.EvidenceRpc;
import java.util.*;
import java.util.concurrent.*;
import org.junit.Test;

/** 模拟实例滚动替换，保证移除实例的连接在在途请求结束后释放。 */
public class DiscoveryRpcClientTest {
  static ServiceInstance i(String id, int port) {
    return new ServiceInstance(id, "127.0.0.1", port, TransportProtocol.THRIFT, "alias", false);
  }

  static class Registry implements RegistryClient {
    volatile List<ServiceInstance> rows;

    public void register(ServiceInstance i) {}

    public void renew(ServiceInstance i) {}

    public void deregister(ServiceInstance i) {}

    public List<ServiceInstance> discover() {
      return rows;
    }

    public void close() {}
  }

  static class Client implements EvidenceRpc, AutoCloseable {
    volatile boolean closed;
    final String id;
    final CountDownLatch entered, release;

    Client(String id, CountDownLatch entered, CountDownLatch release) {
      this.id = id;
      this.entered = entered;
      this.release = release;
    }

    public String submit(String e) {
      entered.countDown();
      try {
        if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("test timeout");
      } catch (InterruptedException ex) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(ex);
      }
      assertFalse(closed);
      return id;
    }

    public void close() {
      closed = true;
    }
  }

  @Test(timeout = 10000)
  public void retiringInstanceWaitsForInflightRequest() throws Exception {
    Registry r = new Registry();
    r.rows = Collections.singletonList(i("old", 10001));
    DiscoveryOptions o = new DiscoveryOptions();
    o.setRefreshMs(60000);
    CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
    Map<String, Client> created = new ConcurrentHashMap<>();
    RpcClientProvider p =
        new RpcClientProvider() {
          public TransportProtocol protocol() {
            return TransportProtocol.THRIFT;
          }

          public EvidenceRpc direct(RpcClientOptions o) {
            throw new UnsupportedOperationException();
          }

          public EvidenceRpc direct(ServiceInstance i, int timeout) {
            Client c =
                new Client(
                    i.id,
                    i.id.equals("old") ? entered : new CountDownLatch(0),
                    i.id.equals("old") ? release : new CountDownLatch(0));
            created.put(i.id, c);
            return c;
          }
        };
    InstanceDirectory directory = new InstanceDirectory(r, o, TransportProtocol.THRIFT, "alias");
    DiscoveryRpcClient client = new DiscoveryRpcClient(directory, p, 1000, 2);
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      Future<String> old = executor.submit(() -> client.submit("a"));
      assertTrue(entered.await(3, TimeUnit.SECONDS));
      r.rows = Collections.singletonList(i("new", 10002));
      directory.refresh();
      assertEquals("new", client.submit("b"));
      assertFalse(created.get("old").closed);
      release.countDown();
      assertEquals("old", old.get(3, TimeUnit.SECONDS));
      assertTrue(created.get("old").closed);
    } finally {
      release.countDown();
      client.close();
      executor.shutdownNow();
    }
    assertTrue(created.get("new").closed);
  }

  @Test
  public void registryModeRejectsStaticAddress() {
    RpcClientOptions o = new RpcClientOptions();
    o.setAddress("127.0.0.1:9092");
    o.getDiscovery().setMode(DiscoveryMode.REGISTRY);
    o.getDiscovery().setType(RegistryType.CONSUL);
    o.getDiscovery().setServerAddress("http://127.0.0.1:8500");
    try {
      o.validate(TransportProtocol.THRIFT);
      fail();
    } catch (IllegalArgumentException expected) {
      assertTrue(expected.getMessage().contains("conflicts"));
    }
  }
}
