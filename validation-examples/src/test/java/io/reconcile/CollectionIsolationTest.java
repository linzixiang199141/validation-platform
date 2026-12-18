package io.reconcile;

import static org.junit.Assert.*;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.support.Json;
import io.reconcile.sdk.capture.AsyncEvidencePublisher;
import io.reconcile.sdk.capture.CaptureBinding;
import io.reconcile.sdk.capture.Collector;
import io.reconcile.sdk.capture.DeliveryMetrics;
import io.reconcile.sdk.capture.DeliveryOptions;
import io.reconcile.sdk.context.CorrelationScope;
import io.reconcile.sdk.key.RuleKeyResolver;
import io.reconcile.spring.annotation.ReconcileCapture;
import io.reconcile.spring.annotation.ReconcileScope;
import io.reconcile.spring.aop.CaptureAdvisor;
import io.reconcile.spring.aop.CaptureTiming;
import io.reconcile.spring.config.CollectionOptions;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.transaction.support.*;

/** 用受控阻塞和真实代理覆盖队列饱和、业务隔离、快照与事务时机，不依赖真实消息集群。 */
public class CollectionIsolationTest {
  /** 单线程和短队列便于确定性制造饱和，正常发送预算留足测试调度时间。 */
  private DeliveryOptions options() {
    DeliveryOptions o = new DeliveryOptions();
    o.workerThreads = 1;
    o.queueCapacity = 1;
    o.sendAttempts = 1;
    o.sendTimeoutMs = 3000;
    return o;
  }

  /** 构造独立限次采集事件。 */
  private EvidenceEvent event(String id) {
    EvidenceEvent e = new EvidenceEvent();
    e.eventId = id;
    e.appId = "trade-source";
    e.sceneId = "LIMIT_CHECK";
    e.planId = "limit";
    e.side = "CANDIDATE";
    e.matchKey = id;
    e.result = Json.tree(Collections.singletonMap("allowed", true));
    return e;
  }

  /** 模拟传输层确认。 */
  private Receipt receipt(EvidenceEvent event) {
    return new Receipt(event.eventId, "ACCEPTED");
  }

  /** 默认异步不等待发送；满队列丢弃，原事件修改不影响队列内快照。 */
  @Test
  public void asyncDropAndImmutableSnapshot() throws Exception {
    CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
    List<EvidenceEvent> delivered = Collections.synchronizedList(new ArrayList<>());
    DeliveryMetrics metrics = new DeliveryMetrics();
    try (AsyncEvidencePublisher publisher =
        new AsyncEvidencePublisher(
            e -> {
              entered.countDown();
              assertTrue(release.await(2, TimeUnit.SECONDS));
              delivered.add(e);
              return receipt(e);
            },
            options(),
            metrics)) {
      try {
        assertTrue(publisher.publish(event("one")));
        assertTrue(entered.await(2, TimeUnit.SECONDS));
        EvidenceEvent second = event("two");
        assertTrue(publisher.publish(second));
        ((ObjectNode) second.result).put("allowed", false);
        assertFalse(publisher.publish(event("three")));
        assertEquals(1, publisher.queueSize());
        assertEquals(1, metrics.dropped.get());
        assertEquals(0, metrics.callerRuns.get());
      } finally {
        release.countDown();
      }
    }
    assertEquals(2, metrics.delivered.get());
    assertEquals(2, metrics.queued.get());
    assertEquals(1, metrics.failed.get());
    assertTrue(delivered.get(1).result.path("allowed").booleanValue());
  }

  /** 队列满时提交者确实被占用等待，关闭后不会再进入调用线程回退。 */
  @Test
  public void callerRunsIsSelectableAndCloseAlwaysRejects() throws Exception {
    DeliveryOptions o = options();
    o.overflowPolicy = DeliveryOptions.OverflowPolicy.CALLER_RUNS;
    DeliveryMetrics metrics = new DeliveryMetrics();
    CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
    ExecutorService caller = Executors.newSingleThreadExecutor();
    AsyncEvidencePublisher publisher =
        new AsyncEvidencePublisher(
            e -> {
              entered.countDown();
              assertTrue(release.await(2, TimeUnit.SECONDS));
              return receipt(e);
            },
            o,
            metrics);
    try {
      assertTrue(publisher.publish(event("one")));
      assertTrue(entered.await(2, TimeUnit.SECONDS));
      assertTrue(publisher.publish(event("two")));
      Future<Boolean> third = caller.submit(() -> publisher.publish(event("three")));
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
      while (metrics.callerRuns.get() == 0 && System.nanoTime() < deadline) Thread.yield();
      assertEquals(1, metrics.callerRuns.get());
      assertFalse(third.isDone());
      release.countDown();
      assertTrue(third.get(2, TimeUnit.SECONDS));
      publisher.close();
      assertFalse(publisher.publish(event("after-close")));
      assertEquals(1, metrics.callerRuns.get());
      assertEquals(1, metrics.closedRejected.get());
      assertEquals(0, metrics.dropped.get());
    } finally {
      release.countDown();
      publisher.close();
      caller.shutdownNow();
    }
  }

  /** SYNC 不使用编排队列，调用者等待传输确认，并保留其原有关联上下文。 */
  @Test
  public void synchronousWaitAndContextIsolation() throws Exception {
    DeliveryOptions o = options();
    o.deliveryMode = DeliveryOptions.DeliveryMode.SYNC;
    CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
    DeliveryMetrics metrics = new DeliveryMetrics();
    ExecutorService caller = Executors.newSingleThreadExecutor();
    try (AsyncEvidencePublisher publisher =
        new AsyncEvidencePublisher(
            e -> {
              assertNull(CorrelationScope.current());
              entered.countDown();
              assertTrue(release.await(2, TimeUnit.SECONDS));
              return receipt(e);
            },
            o,
            metrics)) {
      try {
        Future<Boolean> pending =
            caller.submit(
                () -> {
                  try (CorrelationScope scope = CorrelationScope.open("LIMIT_CHECK")) {
                    String key = CorrelationScope.current().reconcileKey;
                    boolean result = publisher.publish(event("sync"));
                    assertEquals(key, CorrelationScope.current().reconcileKey);
                    return result;
                  }
                });
        assertTrue(entered.await(2, TimeUnit.SECONDS));
        assertFalse(pending.isDone());
        assertEquals(0, publisher.queueSize());
        release.countDown();
        assertTrue(pending.get(2, TimeUnit.SECONDS));
        assertEquals(1, metrics.synchronous.get());
        assertEquals(1, metrics.delivered.get());
        assertEquals(0, metrics.queued.get());
      } finally {
        release.countDown();
        caller.shutdownNow();
      }
    }
  }

  /** 不响应中断的传输也只能占用固定线程；超时不会重复启动同一事件的发送。 */
  @Test
  public void timeoutBoundsWaitAndDoesNotCreateUnlimitedTransportThreads() throws Exception {
    DeliveryOptions o = options();
    o.deliveryMode = DeliveryOptions.DeliveryMode.SYNC;
    o.sendTimeoutMs = 80;
    o.sendAttempts = 3;
    CountDownLatch release = new CountDownLatch(1), exited = new CountDownLatch(1);
    AtomicInteger calls = new AtomicInteger();
    DeliveryMetrics metrics = new DeliveryMetrics();
    ExecutorService caller = Executors.newSingleThreadExecutor();
    try (AsyncEvidencePublisher publisher =
        new AsyncEvidencePublisher(
            e -> {
              calls.incrementAndGet();
              try {
                boolean done = false;
                while (!done) {
                  try {
                    release.await();
                    done = true;
                  } catch (InterruptedException ignored) {
                    /* 模拟不响应中断的老客户端。 */
                  }
                }
                return receipt(e);
              } finally {
                exited.countDown();
              }
            },
            o,
            metrics)) {
      try {
        assertFalse(caller.submit(() -> publisher.publish(event("one"))).get(1, TimeUnit.SECONDS));
        assertFalse(caller.submit(() -> publisher.publish(event("two"))).get(1, TimeUnit.SECONDS));
        assertFalse(
            caller.submit(() -> publisher.publish(event("three"))).get(1, TimeUnit.SECONDS));
        assertEquals(1, calls.get());
        assertEquals(1, publisher.activeTransportCount());
        assertEquals(3, metrics.timedOut.get());
        assertEquals(3, metrics.failed.get());
        assertEquals(0, metrics.delivered.get());
      } finally {
        release.countDown();
        caller.shutdownNow();
      }
      assertTrue(exited.await(2, TimeUnit.SECONDS));
    }
  }

  /** 每次重试使用相同幂等标识及独立快照；永久协议错误不重试。 */
  @Test
  public void retryCopiesAndPermanentFailure() {
    DeliveryOptions o = options();
    o.deliveryMode = DeliveryOptions.DeliveryMode.SYNC;
    o.sendAttempts = 3;
    AtomicInteger calls = new AtomicInteger();
    DeliveryMetrics metrics = new DeliveryMetrics();
    try (AsyncEvidencePublisher publisher =
        new AsyncEvidencePublisher(
            e -> {
              assertEquals("retry", e.eventId);
              assertTrue(e.result.path("allowed").booleanValue());
              if (calls.incrementAndGet() == 1) {
                ((ObjectNode) e.result).put("allowed", false);
                throw new IllegalStateException("temporary");
              }
              return receipt(e);
            },
            o,
            metrics)) {
      assertTrue(publisher.publish(event("retry")));
    }
    assertEquals(2, calls.get());
    calls.set(0);
    try (AsyncEvidencePublisher publisher =
        new AsyncEvidencePublisher(
            e -> {
              calls.incrementAndGet();
              throw new ProtocolException(400, "bad input");
            },
            o,
            metrics)) {
      assertFalse(publisher.publish(event("bad")));
    }
    assertEquals(1, calls.get());
    assertEquals(1, metrics.failed.get());
  }

  /** 超大、过深报文整条拒绝，不调用传输，不使用截断数据参与比对。 */
  @Test
  public void snapshotBoundsAndOptionCopy() {
    DeliveryOptions o = options();
    o.deliveryMode = DeliveryOptions.DeliveryMode.SYNC;
    o.maxSnapshotBytes = 1024;
    o.maxSnapshotDepth = 4;
    AtomicInteger calls = new AtomicInteger();
    DeliveryMetrics metrics = new DeliveryMetrics();
    try (AsyncEvidencePublisher publisher =
        new AsyncEvidencePublisher(
            e -> {
              calls.incrementAndGet();
              return receipt(e);
            },
            o,
            metrics)) {
      o.maxSnapshotBytes = 1048576;
      publisher.options().maxSnapshotBytes = 1048576;
      EvidenceEvent large = event("large");
      ((ObjectNode) large.result).put("blob", new String(new char[2048]).replace('\0', 'x'));
      assertFalse(publisher.publish(large));
      EvidenceEvent deep = event("deep");
      ObjectNode cursor = (ObjectNode) deep.result;
      for (int i = 0; i < 10; i++) cursor = cursor.putObject("nested");
      assertFalse(publisher.publish(deep));
      assertEquals(0, calls.get());
      assertEquals(2, metrics.snapshotRejected.get());
      assertEquals(2, metrics.captureFailed.get());
    }
  }

  /** 无采样和上下文模式未命中采样时，不触发业务对象 getter。 */
  @Test
  public void samplingBeforeSnapshot() {
    DeliveryMetrics metrics = new DeliveryMetrics();
    try (AsyncEvidencePublisher publisher =
        new AsyncEvidencePublisher(this::receipt, options(), metrics)) {
      CaptureBinding b = binding();
      b.sampleRate = 0;
      Collector collector = new Collector(Arrays.asList(b), new RuleKeyResolver(), publisher);
      assertTrue(
          collector.capture(
              "limit", new Object[] {new BrokenResult()}, new BrokenResult(), null, null, null));
      b.sampleRate = Double.MIN_VALUE;
      collector = new Collector(Arrays.asList(b), new RuleKeyResolver(), publisher);
      try (CorrelationScope scope = CorrelationScope.open("LIMIT_CHECK")) {
        assertTrue(
            collector.capture(
                "limit", new Object[] {new BrokenResult()}, new BrokenResult(), null, null, null));
      }
      assertEquals(2, metrics.sampledOut.get());
      assertEquals(0, metrics.captureFailed.get());
    }
  }

  /** 绑定当前限次场景，匹配测试注解。 */
  private CaptureBinding binding() {
    CaptureBinding b = new CaptureBinding();
    b.bindingId = "limit";
    b.appId = "trade-source";
    b.sceneId = "LIMIT_CHECK";
    b.planId = "limit";
    b.side = "CANDIDATE";
    return b;
  }

  /** 无法序列化的业务返回对象，用于验证采集失败不改写原返回值。 */
  public static class BrokenResult {
    /** getter 抛普通运行时异常。 */
    public String getValue() {
      throw new IllegalArgumentException("getter failure");
    }
  }

  /** 代理业务接口。 */
  public interface Business {
    Object compute(Object value);

    Object failing(Object value);

    Object invalidScope(Object value);

    Object committed(Object value);
  }

  /** 测试业务保留返回对象引用和固定异常实例。 */
  public static class Limits implements Business {
    /** 原始业务异常必须原样传递。 */
    final IllegalStateException error = new IllegalStateException("business error");

    @ReconcileCapture(binding = "limit")
    public Object compute(Object value) {
      return value;
    }

    @ReconcileCapture(binding = "limit")
    public Object failing(Object value) {
      throw error;
    }

    @ReconcileScope(scene = "invalid scene")
    @ReconcileCapture(binding = "limit")
    public Object invalidScope(Object value) {
      return value;
    }

    @ReconcileCapture(binding = "limit", timing = CaptureTiming.AFTER_COMMIT)
    public Object committed(Object value) {
      return value;
    }
  }

  /** 经真实 Spring Advisor 代理，非手动调用采集方法。 */
  private Business proxy(Limits target, AsyncEvidencePublisher publisher) {
    Collector collector = new Collector(Arrays.asList(binding()), new RuleKeyResolver(), publisher);
    ProxyFactory factory = new ProxyFactory(target);
    factory.addAdvisor(
        new CaptureAdvisor(collector, Collections.emptyMap(), Collections.emptyMap()));
    return (Business) factory.getProxy();
  }

  /** 采集 getter 错误与作用域建立错误均不覆盖原业务结果或异常。 */
  @Test
  public void advisorFailsOpenForCaptureAndScopeErrors() {
    DeliveryMetrics metrics = new DeliveryMetrics();
    try (AsyncEvidencePublisher publisher =
        new AsyncEvidencePublisher(this::receipt, options(), metrics)) {
      Limits target = new Limits();
      Business business = proxy(target, publisher);
      BrokenResult value = new BrokenResult();
      try (CorrelationScope scope = CorrelationScope.open("LIMIT_CHECK")) {
        String key = CorrelationScope.current().reconcileKey;
        assertSame(value, business.compute(value));
        try {
          business.failing(value);
          fail();
        } catch (IllegalStateException actual) {
          assertSame(target.error, actual);
        }
        assertSame(value, business.invalidScope(value));
        assertEquals(key, CorrelationScope.current().reconcileKey);
      }
      assertNull(CorrelationScope.current());
      assertEquals(3, metrics.captureFailed.get());
      assertEquals(0, metrics.queued.get());
    }
  }

  /** 事务返回时固定快照，提交后才投递；同步模式同样保留该时序。 */
  @Test
  public void afterCommitUsesReturnTimeSnapshotInSyncMode() {
    DeliveryOptions o = options();
    o.deliveryMode = DeliveryOptions.DeliveryMode.SYNC;
    List<EvidenceEvent> events = new ArrayList<>();
    try (AsyncEvidencePublisher publisher =
            new AsyncEvidencePublisher(
                e -> {
                  events.add(e);
                  return receipt(e);
                },
                o,
                new DeliveryMetrics());
        CorrelationScope scope = CorrelationScope.open("LIMIT_CHECK")) {
      Business business = proxy(new Limits(), publisher);
      TransactionSynchronizationManager.setActualTransactionActive(true);
      TransactionSynchronizationManager.initSynchronization();
      try {
        Map<String, Object> result = new HashMap<>();
        result.put("allowed", true);
        assertSame(result, business.committed(result));
        assertTrue(events.isEmpty());
        result.put("allowed", false);
        for (TransactionSynchronization sync :
            TransactionSynchronizationManager.getSynchronizations()) sync.afterCommit();
        assertEquals(1, events.size());
        assertTrue(events.get(0).result.path("allowed").booleanValue());
      } finally {
        TransactionSynchronizationManager.clearSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(false);
      }
    }
  }

  /** 非法池/枚举/超时必须启动失败，旧 JSON 不填新字段保持默认异步丢弃。 */
  @Test
  public void configurationValidationAndLegacyDefaults() {
    CollectionOptions legacy =
        Json.read("{\"queueCapacity\":4,\"sendAttempts\":2}", CollectionOptions.class);
    legacy.validate();
    assertEquals(DeliveryOptions.DeliveryMode.ASYNC, legacy.deliveryMode);
    assertEquals(DeliveryOptions.OverflowPolicy.DROP_AND_COUNT, legacy.overflowPolicy);
    List<DeliveryOptions> invalid = new ArrayList<>();
    DeliveryOptions o = options();
    o.workerThreads = 0;
    invalid.add(o);
    o = options();
    o.overflowPolicy = null;
    invalid.add(o);
    o = options();
    o.sendTimeoutMs = 0;
    invalid.add(o);
    o = options();
    o.sendAttempts = 11;
    invalid.add(o);
    for (DeliveryOptions bad : invalid) {
      try (AsyncEvidencePublisher ignored =
          new AsyncEvidencePublisher(this::receipt, bad, new DeliveryMetrics())) {
        fail();
      } catch (IllegalArgumentException expected) {
        assertNotNull(expected.getMessage());
      }
    }
  }
}
