package io.reconcile;

import static org.junit.Assert.*;

import com.alibaba.ttl.threadpool.TtlExecutors;
import com.fasterxml.jackson.databind.JsonNode;
import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.support.Json;
import io.reconcile.api.transport.EvidenceTransport;
import io.reconcile.engine.RuleEngine;
import io.reconcile.sdk.capture.AsyncEvidencePublisher;
import io.reconcile.sdk.capture.CaptureBinding;
import io.reconcile.sdk.capture.Collector;
import io.reconcile.sdk.capture.DeliveryMetrics;
import io.reconcile.sdk.context.ContextAwareExecutor;
import io.reconcile.sdk.context.ContextCarrier;
import io.reconcile.sdk.context.CorrelationContext;
import io.reconcile.sdk.context.CorrelationScope;
import io.reconcile.sdk.key.RuleKeyResolver;
import io.reconcile.sdk.transport.FallbackEvidenceTransport;
import io.reconcile.sdk.transport.RoutingEvidenceTransport;
import io.reconcile.server.schedule.PlatformWorker;
import io.reconcile.server.service.ValidationService;
import io.reconcile.store.Database;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.*;

/** 对重构新增的关联、平台规则、隔离与传输行为做回归，不依赖真实 ROCKETMQ/HTTP 集群。 */
public class CollectionAndRulesTest {
  private CaptureBinding binding(String side) {
    CaptureBinding b = new CaptureBinding();
    b.bindingId = side;
    b.appId = "trade-source";
    b.sceneId = "LIMIT_CHECK";
    b.planId = "limit-config";
    b.side = side;
    return b;
  }

  private ScenePlan plan() {
    ScenePlan p = new ScenePlan();
    p.appId = "trade-source";
    p.sceneId = "LIMIT_CHECK";
    p.planId = "limit-config";
    p.validationType = ValidationType.PAIR_COMPARE;
    p.sources.put("BASELINE", p.appId);
    p.sources.put("CANDIDATE", p.appId);
    ExecutorSpec e = new ExecutorSpec();
    e.executorRef = "platform";
    e.principal = "platform";
    p.executors.put("platform", e);
    CheckSpec c = new CheckSpec();
    c.checkId = "decision";
    c.mode = RuleMode.FIELD_COMPARE;
    c.params =
        Json.read(
            "{\"left\":{\"path\":\"/results/BASELINE/result/allowed\"},\"right\":{\"path\":\"/results/CANDIDATE/result/pass\"}}",
            JsonNode.class);
    p.checks.add(c);
    return p;
  }

  private EvidenceEvent event(String side, String key, Object payload) {
    EvidenceEvent e = new EvidenceEvent();
    e.appId = "trade-source";
    e.sceneId = "LIMIT_CHECK";
    e.planId = "limit-config";
    e.runId = "default";
    e.matchKey = key;
    e.side = side;
    e.eventId = UUID.randomUUID().toString();
    e.observedAt = System.currentTimeMillis();
    e.result = Json.tree(payload);
    return e;
  }

  private ValidationTask task(CheckSpec rule) {
    ValidationTask t = new ValidationTask();
    t.executor = new ExecutorSpec();
    t.executor.type = ExecutorType.BUILTIN;
    t.deadlineAt = System.currentTimeMillis() + 5000;
    t.checks.add(rule);
    return t;
  }

  private CheckSpec rule(RuleMode mode, String config) {
    CheckSpec c = new CheckSpec();
    c.checkId = "rule";
    c.mode = mode;
    c.params = Json.read(config, JsonNode.class);
    return c;
  }

  @Test
  public void contextAcrossThreadAndCleanup() throws Exception {
    ExecutorService executor = Executors.newSingleThreadExecutor();
    CompletableFuture<String> result = new CompletableFuture<>();
    try {
      try (CorrelationScope s = CorrelationScope.open("LIMIT_CHECK")) {
        String expected = CorrelationScope.current().reconcileKey;
        new ContextAwareExecutor(executor)
            .execute(() -> result.complete(CorrelationScope.current().reconcileKey));
        assertEquals(expected, result.get(2, TimeUnit.SECONDS));
      }
      assertNull(CorrelationScope.current());
      assertNull(executor.submit(CorrelationScope::current).get());
    } finally {
      executor.shutdownNow();
    }
  }

  /** 已存在的同一工作线程依次处理不同请求和无上下文任务，不允许串关联键。 */
  @Test
  public void ttlReusedWorkerAndCallable() throws Exception {
    ExecutorService raw = Executors.newSingleThreadExecutor();
    ExecutorService ttl = TtlExecutors.getTtlExecutorService(raw);
    try {
      assertNull(raw.submit(CorrelationScope::current).get(2, TimeUnit.SECONDS));
      for (String key : Arrays.asList("request-A", "request-B")) {
        try (CorrelationScope scope =
            CorrelationScope.bind(new CorrelationContext("LIMIT_CHECK", key))) {
          assertEquals(
              key,
              ttl.submit(() -> CorrelationScope.current().reconcileKey).get(2, TimeUnit.SECONDS));
        }
      }
      assertNull(ttl.submit(CorrelationScope::current).get(2, TimeUnit.SECONDS));
      assertNull(raw.submit(CorrelationScope::current).get(2, TimeUnit.SECONDS));
    } finally {
      raw.shutdownNow();
    }
  }

  /** 排队期间提交线程已退出作用域，任务仍应使用提交时捕获的标识。 */
  @Test
  public void ttlCapturesAtSubmissionBeforeScopeCloses() throws Exception {
    ExecutorService raw = Executors.newSingleThreadExecutor();
    CountDownLatch release = new CountDownLatch(1);
    CompletableFuture<CorrelationContext> result;
    try {
      raw.submit(
          () -> {
            release.await();
            return null;
          });
      try (CorrelationScope scope =
          CorrelationScope.bind(new CorrelationContext("LIMIT_CHECK", "queued"))) {
        result =
            CompletableFuture.supplyAsync(CorrelationScope::current, new ContextAwareExecutor(raw));
      }
      release.countDown();
      assertEquals("queued", result.get(2, TimeUnit.SECONDS).reconcileKey);
      assertNull(raw.submit(CorrelationScope::current).get(2, TimeUnit.SECONDS));
    } finally {
      release.countDown();
      raw.shutdownNow();
    }
  }

  /** 工作线程原有作用域在异常后恢复；无上下文的提交不能看到工作线程原有标识。 */
  @Test
  public void ttlRestoresWorkerContextAfterFailure() throws Exception {
    ExecutorService raw = Executors.newSingleThreadExecutor();
    ExecutorService ttl = TtlExecutors.getTtlExecutorService(raw);
    CorrelationScope workerScope = null;
    try {
      workerScope =
          raw.submit(() -> CorrelationScope.bind(new CorrelationContext("WORKER", "original")))
              .get(2, TimeUnit.SECONDS);
      try (CorrelationScope scope =
          CorrelationScope.bind(new CorrelationContext("LIMIT_CHECK", "request"))) {
        Future<Object> failed =
            ttl.submit(
                () -> {
                  assertEquals("request", CorrelationScope.current().reconcileKey);
                  throw new IllegalStateException("calculation failed");
                });
        try {
          failed.get(2, TimeUnit.SECONDS);
          fail("Expected task exception");
        } catch (ExecutionException expected) {
          assertTrue(expected.getCause() instanceof IllegalStateException);
        }
      }
      assertEquals(
          "original",
          raw.submit(() -> CorrelationScope.current().reconcileKey).get(2, TimeUnit.SECONDS));
      assertNull(ttl.submit(CorrelationScope::current).get(2, TimeUnit.SECONDS));
      assertEquals(
          "original",
          raw.submit(() -> CorrelationScope.current().reconcileKey).get(2, TimeUnit.SECONDS));
    } finally {
      final CorrelationScope cleanup = workerScope;
      try {
        if (cleanup != null) raw.submit(cleanup::close).get(2, TimeUnit.SECONDS);
      } finally {
        raw.shutdownNow();
      }
    }
  }

  /** 同线程执行时，即使任务忘记关闭内层作用域且抛异常，也应恢复外层请求。 */
  @Test
  public void ttlInlineExecutorRestoresOuterContext() {
    try (CorrelationScope outer =
        CorrelationScope.bind(new CorrelationContext("LIMIT_CHECK", "outer"))) {
      try {
        new ContextAwareExecutor(Runnable::run)
            .execute(
                () -> {
                  CorrelationScope.open("INNER");
                  throw new IllegalStateException("failed");
                });
        fail("Expected task exception");
      } catch (IllegalStateException expected) {
        assertEquals("failed", expected.getMessage());
      }
      assertEquals("outer", CorrelationScope.current().reconcileKey);
    }
    assertNull(CorrelationScope.current());
  }

  @Test
  public void nestedScopeAndCarrierRestore() {
    try (CorrelationScope outer = CorrelationScope.open("A")) {
      String key = CorrelationScope.current().reconcileKey;
      Map<String, String> headers = new HashMap<>();
      ContextCarrier.inject(headers);
      try (CorrelationScope inner = CorrelationScope.open("B")) {
        try (CorrelationScope restored = ContextCarrier.restore(headers)) {
          assertEquals(key, CorrelationScope.current().reconcileKey);
        }
        assertEquals("B", CorrelationScope.current().sceneId);
      }
      assertEquals(key, CorrelationScope.current().reconcileKey);
    }
    assertNull(CorrelationScope.current());
  }

  @Test
  public void ruleKeyDifferentFieldNames() {
    CaptureBinding a = binding("BASELINE"), b = binding("CANDIDATE");
    a.keyPaths.put("operation", "/args/0/requestId");
    b.keyPaths.put("operation", "/args/0/bizNo");
    a.keyTransforms.put("operation", "STRING");
    b.keyTransforms.put("operation", "STRING");
    RuleKeyResolver resolver = new RuleKeyResolver();
    assertEquals(
        resolver.resolve(
            a,
            Json.tree(
                Collections.singletonMap(
                    "args", Arrays.asList(Collections.singletonMap("requestId", 17))))),
        resolver.resolve(
            b,
            Json.tree(
                Collections.singletonMap(
                    "args", Arrays.asList(Collections.singletonMap("bizNo", "17"))))));
  }

  @Test(expected = IllegalArgumentException.class)
  public void missingKeyNeverInventsRandomIdentifier() {
    CaptureBinding b = binding("B");
    b.keyPaths.put("id", "/missing");
    new RuleKeyResolver().resolve(b, Json.tree(Collections.emptyMap()));
  }

  @Test
  public void immutableCaptureAndMissingContext() {
    List<EvidenceEvent> sent = Collections.synchronizedList(new ArrayList<>());
    DeliveryMetrics metrics = new DeliveryMetrics();
    AsyncEvidencePublisher publisher =
        new AsyncEvidencePublisher(
            e -> {
              sent.add(e);
              return new Receipt(e.eventId, "ACCEPTED");
            },
            8,
            1,
            metrics);
    Collector c =
        new Collector(Arrays.asList(binding("BASELINE")), new RuleKeyResolver(), publisher);
    assertFalse(c.capture("BASELINE", new Object[0], true, Collections.emptyMap(), null, null));
    Map<String, Object> payload = new HashMap<>();
    payload.put("allowed", true);
    try (CorrelationScope scope = CorrelationScope.open("LIMIT_CHECK")) {
      EvidenceEvent e =
          c.prepare("BASELINE", new Object[0], payload, Collections.emptyMap(), null, "stable");
      payload.put("allowed", false);
      c.publish(e);
    }
    publisher.close();
    assertEquals(1, metrics.captureFailed.get());
    assertTrue(sent.get(0).result.path("allowed").booleanValue());
  }

  @Test
  public void fallbackPreservesEventAndOpensCircuit() throws Exception {
    AtomicInteger primary = new AtomicInteger();
    List<String> ids = new ArrayList<>();
    DeliveryMetrics metrics = new DeliveryMetrics();
    FallbackEvidenceTransport transport =
        new FallbackEvidenceTransport(
            e -> {
              primary.incrementAndGet();
              throw new java.io.IOException("down");
            },
            e -> {
              ids.add(e.eventId);
              return new Receipt(e.eventId, "ACCEPTED");
            },
            60000,
            metrics);
    EvidenceEvent e = event("BASELINE", "x", true);
    transport.send(e);
    transport.send(e);
    assertEquals(1, primary.get());
    assertEquals(Arrays.asList(e.eventId, e.eventId), ids);
    assertEquals(2, metrics.fallback.get());
  }

  @Test
  public void tenantTransportRoutesAreExplicit() throws Exception {
    AtomicInteger a = new AtomicInteger();
    Map<String, EvidenceTransport> routes = new HashMap<>();
    routes.put(
        "trade-source",
        e -> {
          a.incrementAndGet();
          return new Receipt(e.eventId, "ACCEPTED");
        });
    RoutingEvidenceTransport transport = new RoutingEvidenceTransport(routes);
    EvidenceEvent e = event("BASELINE", "x", true);
    transport.send(e);
    e.appId = "unknown";
    try {
      transport.send(e);
      fail();
    } catch (ProtocolException expected) {
      assertEquals(422, expected.status);
    }
    assertEquals(1, a.get());
  }

  @Test
  public void fieldMappingAndSingleAssertion() {
    RuleEngine engine = new RuleEngine();
    CheckSpec c = plan().checks.get(0);
    ValidationTask t = task(c);
    t.results.put("BASELINE", event("BASELINE", "x", Collections.singletonMap("allowed", true)));
    t.results.put("CANDIDATE", event("CANDIDATE", "x", Collections.singletonMap("pass", false)));
    assertEquals(CheckStatus.FAIL, engine.execute(t, c).status);
    CheckSpec a =
        rule(
            RuleMode.ASSERTION,
            "{\"assertion\":{\"op\":\"EQUAL\",\"args\":[{\"path\":\"/results/CANDIDATE/result/pass\"},{\"op\":\"LTE\",\"args\":[{\"op\":\"ADD\",\"args\":[{\"literal\":3},{\"literal\":1}]},{\"literal\":3}]}]}}");
    assertEquals(CheckStatus.PASS, engine.execute(t, a).status);
  }

  @Test
  public void missingAndSkippedCannotBePass() {
    RuleEngine engine = new RuleEngine();
    CheckSpec c = plan().checks.get(0);
    ValidationTask t = task(c);
    assertEquals(CheckStatus.UNCOMPARABLE, engine.execute(t, c).status);
    CheckSpec a =
        rule(RuleMode.ASSERTION, "{\"when\":{\"literal\":false},\"assertion\":{\"literal\":true}}");
    assertEquals(CheckStatus.SKIP, engine.execute(t, a).status);
  }

  @Test
  public void aggregateAndCompleteness() {
    RuleEngine engine = new RuleEngine();
    CheckSpec c =
        rule(
            RuleMode.AGGREGATE_COMPARE,
            "{\"left\":{\"source\":{\"path\":\"/results/BASELINE/result\"},\"aggregate\":\"SUM\",\"itemPath\":\"/count\"},\"right\":{\"source\":{\"path\":\"/results/CANDIDATE/result\"},\"aggregate\":\"SUM\",\"itemPath\":\"/count\"}}");
    ValidationTask t = task(c);
    t.results.put(
        "BASELINE",
        event(
            "BASELINE",
            "x",
            Arrays.asList(
                Collections.singletonMap("count", 2), Collections.singletonMap("count", 3))));
    t.results.put(
        "CANDIDATE", event("CANDIDATE", "x", Arrays.asList(Collections.singletonMap("count", 5))));
    assertEquals(CheckStatus.PASS, engine.execute(t, c).status);
    CheckSpec complete = rule(RuleMode.COMPLETENESS, "{\"sides\":[\"BASELINE\",\"CANDIDATE\"]}");
    assertEquals(CheckStatus.PASS, engine.execute(t, complete).status);
  }

  @Test
  public void extensionOnlyInPlatform() {
    RuleEngine engine = new RuleEngine();
    CheckSpec c = rule(RuleMode.ASSERTION, "{}");
    c.validatorId = "LIMIT_EXTENSION";
    ValidationTask t = task(c);
    t.executor.type = ExecutorType.EXTENSION;
    assertEquals(CheckStatus.ERROR, engine.execute(t, c).status);
    engine.register(
        c.validatorId,
        (input, spec) -> CheckResult.of(spec.checkId, CheckStatus.PASS, "EXTENSION_OK"));
    assertEquals(CheckStatus.PASS, engine.execute(t, c).status);
  }

  @Test
  public void luaRunsOnPlatformAndCannotLoopForever() {
    RuleEngine engine = new RuleEngine();
    CheckSpec c =
        rule(
            RuleMode.ASSERTION,
            "{\"script\":\"return input.results.CANDIDATE.result.allowed == true\"}");
    ValidationTask t = task(c);
    t.executor.type = ExecutorType.SCRIPT;
    t.results.put("CANDIDATE", event("CANDIDATE", "x", Collections.singletonMap("allowed", true)));
    CheckResult luaResult = engine.execute(t, c);
    assertEquals(Json.write(luaResult), CheckStatus.PASS, luaResult.status);
    c.params = Json.tree(Collections.singletonMap("script", "while true do end"));
    t.checks = Arrays.asList(c);
    t.deadlineAt = System.currentTimeMillis() + 300;
    assertEquals("SCRIPT_TIMEOUT", engine.execute(t, c).reasonCode);
  }

  @Test
  public void secondSideTriggersPlatformComparison() throws Exception {
    Database db = PlatformTest.database();
    ValidationService service = new ValidationService(db);
    ScenePlan p = plan();
    service.registerScene("admin", p);
    Receipt first =
        service.submitEvidence(
            p.appId, event("BASELINE", "join", Collections.singletonMap("allowed", true)));
    assertTrue(service.queryCase(p.appId, first.id).tasks.isEmpty());
    service.submitEvidence(
        p.appId, event("CANDIDATE", "join", Collections.singletonMap("pass", false)));
    try (PlatformWorker worker = new PlatformWorker(db, service)) {
      worker.dispatchDue(System.currentTimeMillis());
      long until = System.currentTimeMillis() + 3000;
      while ("WAIT".equals(service.queryCase(p.appId, first.id).status)
          && System.currentTimeMillis() < until) Thread.sleep(10);
      assertEquals("DIFF", service.queryCase(p.appId, first.id).status);
      assertNotNull(service.queryFinding(p.appId, first.id));
    }
  }

  @Test
  public void plansAndStagesNeverMix() {
    Database db = PlatformTest.database();
    ValidationService s = new ValidationService(db);
    ScenePlan p = plan();
    s.registerScene("admin", p);
    EvidenceEvent e = event("BASELINE", "same", true);
    String a = s.submitEvidence(p.appId, e).id;
    e = event("BASELINE", "same", true);
    e.stage = "COMMITTED";
    String b = s.submitEvidence(p.appId, e).id;
    assertNotEquals(a, b);
    p.planId = "another";
    s.registerScene("admin", p);
    e = event("BASELINE", "same", true);
    e.planId = p.planId;
    assertNotEquals(a, s.submitEvidence(p.appId, e).id);
  }

  /** 消息重投重新映射时固定源时间，确保同 eventId 的快照摘要一致。 */
  @Test
  public void sourceTimestampMakesMessageReplayIdempotent() {
    CaptureBinding b = binding("BASELINE");
    b.correlationMode = CaptureBinding.CorrelationMode.RULE;
    b.keyPaths.put("operation", "/args/0/id");
    b.observedAtPath = "/args/0/eventTime";
    DeliveryMetrics metrics = new DeliveryMetrics();
    try (AsyncEvidencePublisher publisher =
        new AsyncEvidencePublisher(e -> new Receipt(e.eventId, "ACCEPTED"), 8, 1, metrics)) {
      Collector collector = new Collector(Arrays.asList(b), new RuleKeyResolver(), publisher);
      Map<String, Object> message = new HashMap<>();
      message.put("id", "req");
      message.put("eventTime", 1000L);
      EvidenceEvent a =
          collector.prepare(
              "BASELINE", new Object[] {message}, true, Collections.emptyMap(), null, "event");
      EvidenceEvent c =
          collector.prepare(
              "BASELINE", new Object[] {message}, true, Collections.emptyMap(), null, "event");
      assertEquals(1000, a.observedAt);
      assertEquals(Json.digest(a), Json.digest(c));
    }
  }
}
