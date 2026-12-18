package io.reconcile.discovery;

import static org.junit.Assert.*;

import java.util.*;
import org.junit.Test;

/** 不依赖外部服务的模式隔离、缓存语义、资源清理和矩阵边界验证。 */
public class DiscoveryTest {
  static DiscoveryOptions options() {
    DiscoveryOptions o = new DiscoveryOptions();
    o.setMode(DiscoveryMode.REGISTRY);
    o.setType(RegistryType.CONSUL);
    o.setServerAddress("http://127.0.0.1:8500");
    o.setRefreshMs(60000);
    o.setLeaseSeconds(180);
    return o;
  }

  static ServiceInstance instance(String id) {
    return new ServiceInstance(id, "127.0.0.1", 9092, TransportProtocol.THRIFT, "alias", false);
  }

  static final class Fake implements RegistryClient {
    List<ServiceInstance> list = new ArrayList<>();
    boolean fail, closed;
    int registered, removed;

    public void register(ServiceInstance i) throws Exception {
      registered++;
      if (fail) throw new java.io.IOException();
    }

    public void renew(ServiceInstance i) {}

    public void deregister(ServiceInstance i) {
      removed++;
    }

    public List<ServiceInstance> discover() throws Exception {
      if (fail) throw new java.io.IOException();
      return list;
    }

    public void close() {
      closed = true;
    }
  }

  @Test
  public void directIsDefaultAndRejectsRegistryFields() {
    DiscoveryOptions o = new DiscoveryOptions();
    for (TransportProtocol p : TransportProtocol.values()) DiscoverySupport.validate(p, o);
    o.setType(RegistryType.CONSUL);
    assertRejected(() -> DiscoverySupport.validate(TransportProtocol.THRIFT, o));
  }

  @Test
  public void unsupportedNativeCombinationsFailBeforeLoadingDependencies() {
    for (TransportProtocol p : TransportProtocol.values()) {
      DiscoveryOptions o = options();
      o.setType(RegistryType.TARS);
      final DiscoveryOptions tars = o;
      if (p != TransportProtocol.TARS) assertRejected(() -> DiscoverySupport.validate(p, tars));
      final DiscoveryOptions sofa = options();
      sofa.setType(RegistryType.SOFA);
      if (p != TransportProtocol.SOFA) assertRejected(() -> DiscoverySupport.validate(p, sofa));
    }
  }

  @Test
  public void missingProviderCannotFallBackToDirect() {
    DiscoveryOptions o = options();
    try {
      Registries.open(o, TransportProtocol.THRIFT);
      fail();
    } catch (Exception e) {
      assertTrue(e.getMessage().contains("Missing registry module"));
    }
  }

  @Test
  public void directoryRotatesAndEmptySuccessClearsOldInstances() throws Exception {
    Fake f = new Fake();
    f.list = Arrays.asList(instance("a"), instance("b"));
    try (InstanceDirectory d =
        new InstanceDirectory(f, options(), TransportProtocol.THRIFT, "alias")) {
      assertEquals("a", d.select().id);
      assertEquals("b", d.select().id);
      f.list = Collections.emptyList();
      d.refresh();
      try {
        d.select();
        fail();
      } catch (IllegalStateException expected) {
        assertTrue(expected.getMessage().contains("No healthy"));
      }
    }
    assertTrue(f.closed);
  }

  @Test
  public void failedRefreshCanUseBoundedCacheButZeroStaleFailsImmediately() throws Exception {
    Fake f = new Fake();
    f.list = Collections.singletonList(instance("a"));
    DiscoveryOptions o = options();
    o.setMaxStaleMs(0);
    try (InstanceDirectory d = new InstanceDirectory(f, o, TransportProtocol.THRIFT, "alias")) {
      f.fail = true;
      try {
        d.refresh();
        fail();
      } catch (java.io.IOException expected) {
      }
      assertTrue(d.isRefreshFailed());
      try {
        d.select();
        fail();
      } catch (IllegalStateException expected) {
        assertTrue(expected.getMessage().contains("expired"));
      }
    }
  }

  @Test
  public void shortFailureRetainsLastSuccessfulSnapshot() throws Exception {
    Fake f = new Fake();
    f.list = Collections.singletonList(instance("a"));
    try (InstanceDirectory d =
        new InstanceDirectory(f, options(), TransportProtocol.THRIFT, "alias")) {
      f.fail = true;
      try {
        d.refresh();
      } catch (Exception expected) {
      }
      assertEquals("a", d.select().id);
    }
  }

  @Test
  public void wrongAliasProtocolAndTlsAreExcluded() throws Exception {
    Fake f = new Fake();
    ServiceInstance wrong = instance("wrong");
    wrong.alias = "other";
    ServiceInstance tls = instance("tls");
    tls.secure = true;
    ServiceInstance protocol = instance("grpc");
    protocol.protocol = TransportProtocol.GRPC;
    f.list = Arrays.asList(wrong, tls, protocol, instance("ok"));
    try (InstanceDirectory d =
        new InstanceDirectory(f, options(), TransportProtocol.THRIFT, "alias")) {
      assertEquals(1, d.snapshot().size());
      assertEquals("ok", d.select().id);
    }
  }

  @Test
  public void failedRegistrationClosesAndAttemptsCleanup() {
    Fake f = new Fake();
    f.fail = true;
    ServiceRegistration r = new ServiceRegistration(f, instance("a"), 1000);
    try {
      r.start();
      fail();
    } catch (Exception expected) {
    }
    assertEquals(1, f.registered);
    assertEquals(1, f.removed);
    assertTrue(f.closed);
    r.close();
    assertEquals(1, f.removed);
  }

  @Test
  public void wildcardCannotBePublished() {
    assertRejected(
        () -> new ServiceInstance("id", "0.0.0.0", 9000, TransportProtocol.THRIFT, "alias", false));
  }

  private static void assertRejected(Runnable r) {
    try {
      r.run();
      fail("Expected rejection");
    } catch (IllegalArgumentException expected) {
    }
  }
}
