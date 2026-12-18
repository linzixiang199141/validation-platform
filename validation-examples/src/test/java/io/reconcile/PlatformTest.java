package io.reconcile;

import static org.junit.Assert.*;

import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.security.Signatures;
import io.reconcile.api.support.Json;
import io.reconcile.engine.spi.RuleValidator;
import io.reconcile.remotecompat.LimitExample;
import io.reconcile.server.schedule.PlatformWorker;
import io.reconcile.server.service.ValidationService;
import io.reconcile.store.Database;
import io.reconcile.store.queue.DurableQueue;
import io.reconcile.worker.SceneValidationService;
import io.reconcile.worker.TrafficPolicy;
import io.reconcile.worker.ValidatorRegistry;
import io.reconcile.worker.transport.ValidationReportClient;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.*;

public class PlatformTest {
  Database db;
  ValidationService service;
  AtomicLong now;

  @Before
  public void setup() {
    db = database();
    now = new AtomicLong(System.currentTimeMillis());
    service = new ValidationService(db, now::get);
  }

  static Database database() {
    Database d =
        Database.driver(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=5000", "sa", "");
    d.initialize("/schema.sql");
    return d;
  }

  ScenePlan plan() {
    ScenePlan p = LimitExample.plan("http://127.0.0.1:9999");
    service.registerScene("admin", p);
    return p;
  }

  CaseView submit(String decision) {
    Receipt r =
        service.submitEvidence(
            "trade-source", LimitExample.evidence(UUID.randomUUID().toString(), decision));
    return service.queryCase("trade-source", r.id);
  }

  ValidationReport report(ValidationTask t, CheckStatus status) {
    ValidationReport r = ValidationReport.forTask(t);
    for (CheckSpec c : t.checks) r.checks.add(CheckResult.of(c.checkId, status, "TEST"));
    return r;
  }

  void all(CaseView cv, CheckStatus status) {
    for (TaskState t : cv.tasks.values())
      service.reportValidation(t.task.principal, report(t.task, status));
  }

  void rejects(int status, Runnable r) {
    try {
      r.run();
      fail("Expected rejection");
    } catch (ProtocolException e) {
      assertEquals(status, e.status);
    }
  }

  @Test
  public void sceneRegistryIsolationAndDuplicate() {
    ValidatorRegistry r = new ValidatorRegistry();
    RuleValidator a = c -> null, b = c -> null;
    r.register("app", "A", "rule", a);
    r.register("app", "B", "rule", b);
    assertSame(a, r.find("app", "A", "rule").validator);
    assertSame(b, r.find("app", "B", "rule").validator);
    assertNull(r.find("other", "A", "rule"));
    try {
      r.register("app", "A", "rule", b);
      fail();
    } catch (IllegalArgumentException expected) {
    }
  }

  @Test
  public void mixedTasksWaitUntilEveryExecutorReported() {
    plan();
    CaseView cv = submit("REJECT");
    assertEquals(2, cv.tasks.size());
    Iterator<TaskState> it = cv.tasks.values().iterator();
    ValidationTask t = it.next().task;
    service.reportValidation(t.principal, report(t, CheckStatus.PASS));
    assertEquals("WAIT", service.queryCase(cv.appId, cv.caseId).status);
    t = it.next().task;
    service.reportValidation(t.principal, report(t, CheckStatus.PASS));
    assertEquals("PASS", service.queryCase(cv.appId, cv.caseId).status);
    assertNull(service.queryFinding(cv.appId, cv.caseId));
  }

  @Test
  public void mismatchCreatesFinding() {
    plan();
    CaseView cv = submit("PASS");
    all(cv, CheckStatus.FAIL);
    assertEquals("DIFF", service.queryCase(cv.appId, cv.caseId).status);
    assertEquals("OPEN", service.queryFinding(cv.appId, cv.caseId).resolution);
  }

  @Test
  public void evidenceIdempotencyAndConflict() {
    plan();
    EvidenceEvent e = LimitExample.evidence("same", "PASS");
    Receipt r = service.submitEvidence(e.appId, e);
    assertEquals("DUPLICATE", service.submitEvidence(e.appId, e).status);
    e.result = Json.tree(Collections.singletonMap("decision", "REJECT"));
    rejects(409, () -> service.submitEvidence(e.appId, e));
    assertEquals(2, service.queryCase(e.appId, r.id).tasks.size());
  }

  @Test
  public void evidenceSideOwnership() {
    plan();
    EvidenceEvent e = LimitExample.evidence("same", "PASS");
    rejects(403, () -> service.submitEvidence("other-app", e));
    e.side = "BASELINE";
    rejects(403, () -> service.submitEvidence(e.appId, e));
  }

  @Test
  public void plansAreImmutable() {
    ScenePlan p = plan();
    p.checks.get(0).required = false;
    rejects(409, () -> service.registerScene("admin", p));
  }

  @Test
  public void reportIdentityDigestAndCoverage() {
    plan();
    CaseView cv = submit("PASS");
    ValidationTask t = cv.tasks.values().iterator().next().task;
    ValidationReport r = report(t, CheckStatus.PASS);
    rejects(403, () -> service.reportValidation("attacker", r));
    r.evidenceDigest = "forged";
    rejects(409, () -> service.reportValidation(t.principal, r));
    r.evidenceDigest = t.evidenceDigest;
    r.checks.clear();
    rejects(422, () -> service.reportValidation(t.principal, r));
    r.checks.add(CheckResult.of("unknown", CheckStatus.PASS, "TEST"));
    rejects(422, () -> service.reportValidation(t.principal, r));
  }

  @Test
  public void reportDuplicateCannotOverrideTerminal() {
    plan();
    CaseView cv = submit("PASS");
    ValidationTask t = cv.tasks.values().iterator().next().task;
    ValidationReport r = report(t, CheckStatus.PASS);
    service.reportValidation(t.principal, r);
    assertEquals("DUPLICATE", service.reportValidation(t.principal, r).status);
    r.checks.get(0).status = CheckStatus.FAIL;
    rejects(409, () -> service.reportValidation(t.principal, r));
  }

  @Test
  public void missingAllEvidenceStillExpiresAfterDeclaration() {
    plan();
    EvidenceEvent e = LimitExample.evidence("no-results", "PASS");
    Receipt receipt = service.openCase(e.appId, e);
    now.addAndGet(31000);
    service.expireCase(receipt.id, now.get());
    assertEquals("MISSING", service.queryCase(e.appId, receipt.id).status);
  }

  @Test
  public void oneSidedValidationDoesNotWaitForBaseline() {
    plan();
    CaseView cv = submit("REJECT");
    assertEquals(1, cv.results.size());
    assertEquals(2, cv.tasks.size());
  }

  @Test
  public void taskTimeoutAndLateRecoveryKeepHistory() {
    plan();
    CaseView cv = submit("PASS");
    now.addAndGet(6000);
    for (TaskState t : cv.tasks.values()) service.expireTask(t.task.taskId, now.get());
    assertEquals("ERROR", service.queryCase(cv.appId, cv.caseId).status);
    all(cv, CheckStatus.PASS);
    assertEquals("PASS", service.queryCase(cv.appId, cv.caseId).status);
    Finding f = service.queryFinding(cv.appId, cv.caseId);
    assertEquals("OPEN", f.resolution);
    assertTrue(f.history.size() >= 2);
  }

  @Test
  public void skippedRequiredRuleIsNotPass() {
    plan();
    CaseView cv = submit("PASS");
    all(cv, CheckStatus.SKIP);
    assertEquals("UNCOMPARABLE", service.queryCase(cv.appId, cv.caseId).status);
  }

  @Test
  public void observeOnlyDoesNotBecomePass() {
    ScenePlan p = LimitExample.plan("unused");
    p.validationType = ValidationType.OBSERVE_ONLY;
    p.checks.clear();
    service.registerScene("admin", p);
    CaseView cv = submit("PASS");
    assertEquals("OBSERVED", cv.status);
    assertTrue(cv.tasks.isEmpty());
  }

  @Test
  public void noRulesCannotClaimValidation() {
    ScenePlan p = LimitExample.plan("unused");
    p.checks.clear();
    try {
      service.registerScene("admin", p);
      fail();
    } catch (IllegalArgumentException expected) {
    }
  }

  @Test
  public void pairComparisonAndReconciliationMatching() {
    ScenePlan p = LimitExample.plan("unused");
    p.validationType = ValidationType.PAIR_COMPARE;
    p.sources.clear();
    p.sources.put("SOURCE", "upstream");
    p.sources.put("TARGET", "downstream");
    p.checks.remove(1);
    CheckSpec c = p.checks.get(0);
    c.ruleType = "EQ";
    c.params =
        Json.read(
            "{\"actualPath\":\"/results/SOURCE/result/decision\",\"expectedPath\":\"/results/TARGET/result/decision\"}",
            com.fasterxml.jackson.databind.JsonNode.class);
    service.registerScene("admin", p);
    EvidenceEvent a = LimitExample.evidence("order-key", "PASS");
    a.side = "SOURCE";
    Receipt first = service.submitEvidence("upstream", a);
    assertTrue(service.queryCase(p.appId, first.id).tasks.isEmpty());
    EvidenceEvent b = LimitExample.evidence("order-key", "PASS");
    b.side = "TARGET";
    assertEquals(first.id, service.submitEvidence("downstream", b).id);
    CaseView cv = service.queryCase(p.appId, first.id);
    all(cv, CheckStatus.PASS);
    assertEquals("MATCH", service.queryCase(p.appId, first.id).status);
  }

  @Test
  public void fixesRequirePassingRevalidation() {
    plan();
    CaseView bad = submit("PASS");
    all(bad, CheckStatus.FAIL);
    Handling h = new Handling();
    h.caseId = bad.caseId;
    h.resolution = "FIXED";
    h.note = "fixed";
    try {
      service.handleFinding(bad.appId, h);
      fail();
    } catch (IllegalArgumentException expected) {
    }
    EvidenceEvent e = LimitExample.evidence(bad.matchKey, "REJECT");
    e.runId = "revalidation";
    CaseView good = service.queryCase(e.appId, service.submitEvidence(e.appId, e).id);
    all(good, CheckStatus.PASS);
    h.verifiedCaseId = good.caseId;
    service.handleFinding(bad.appId, h);
    assertEquals("FIXED", service.queryFinding(bad.appId, bad.caseId).resolution);
  }

  /** 回报失败不登记消息；上游重投在进程重建后复用执行结果并完成回报。 */
  @Test
  public void remoteReportFailureRetriesFromTaskWithoutLocalMessageTable() {
    plan();
    ValidationTask t =
        submit("PASS").tasks.values().stream()
            .filter(state -> "limit-worker".equals(state.task.executorRef))
            .findFirst()
            .get()
            .task;
    Database remote = database();
    AtomicInteger validations = new AtomicInteger();
    ValidatorRegistry reg = new ValidatorRegistry();
    reg.register(
        t.appId,
        t.sceneId,
        "LIMIT_DECISION",
        context -> {
          validations.incrementAndGet();
          return LimitExample.limitValidator().validate(context);
        });
    ValidationReportClient unavailable =
        new ValidationReportClient(
            report -> {
              throw new java.io.IOException("offline");
            });
    try (SceneValidationService runner =
        new SceneValidationService(reg, remote, unavailable, 1, 4)) {
      rejects(503, () -> runner.execute(t));
      assertEquals(1, validations.get());
      assertNull(service.queryCase(t.appId, t.caseId).tasks.get(t.taskId).report);
    }
    // 删除消息队列表后重建 worker；重投仍能回报，证明不依赖本地消息表。
    remote.tx(
        connection -> {
          try (java.sql.Statement statement = connection.createStatement()) {
            statement.execute("DROP TABLE durable_work");
          }
          return null;
        });
    ValidationReportClient available =
        new ValidationReportClient(report -> service.reportValidation(t.principal, report));
    try (SceneValidationService restarted =
        new SceneValidationService(reg, remote, available, 1, 4)) {
      assertEquals(CheckStatus.FAIL, restarted.execute(t).checks.get(0).status);
      assertEquals(1, validations.get());
    }
    assertNotNull(service.queryCase(t.appId, t.caseId).tasks.get(t.taskId).report);
  }

  @Test
  public void sdkCachesDuplicateAndCapturesQueriedEvidence() {
    plan();
    ValidationTask t =
        submit("REJECT").tasks.values().stream()
            .filter(s -> "limit-worker".equals(s.task.executorRef))
            .findFirst()
            .get()
            .task;
    Database sdk = database();
    ValidationReportClient reports =
        new ValidationReportClient(r -> new Receipt(r.taskId, "ACCEPTED"));
    AtomicInteger calls = new AtomicInteger();
    ValidatorRegistry reg = new ValidatorRegistry();
    reg.register(
        t.appId,
        t.sceneId,
        "LIMIT_DECISION",
        c -> {
          calls.incrementAndGet();
          return Json.tree(Collections.singletonMap("snapshotId", "history-42"));
        },
        c -> CheckResult.of(c.check.checkId, CheckStatus.PASS, "OK"));
    try (SceneValidationService runner = new SceneValidationService(reg, sdk, reports, 1, 4)) {
      assertEquals(
          "history-42", runner.execute(t).checks.get(0).evidence.get("snapshotId").asText());
      runner.execute(t);
      assertEquals(1, calls.get());
    }
  }

  @Test
  public void sdkMissingValidatorAndExceptionReported() {
    plan();
    ValidationTask t =
        submit("REJECT").tasks.values().stream()
            .filter(s -> "limit-worker".equals(s.task.executorRef))
            .findFirst()
            .get()
            .task;
    Database sdk = database();
    ValidationReportClient reports =
        new ValidationReportClient(r -> new Receipt(r.taskId, "ACCEPTED"));
    try (SceneValidationService runner =
        new SceneValidationService(new ValidatorRegistry(), sdk, reports, 1, 4)) {
      assertEquals("VALIDATOR_NOT_FOUND", runner.execute(t).checks.get(0).reasonCode);
      assertEquals(0, new DurableQueue(sdk).count("PENDING"));
    }
  }

  @Test
  public void boundedSdkTimeout() {
    plan();
    ValidationTask t =
        submit("REJECT").tasks.values().stream()
            .filter(s -> "limit-worker".equals(s.task.executorRef))
            .findFirst()
            .get()
            .task;
    t.deadlineAt = System.currentTimeMillis() + 80;
    Database sdk = database();
    ValidationReportClient reports =
        new ValidationReportClient(r -> new Receipt(r.taskId, "ACCEPTED"));
    ValidatorRegistry reg = new ValidatorRegistry();
    reg.register(
        t.appId,
        t.sceneId,
        "LIMIT_DECISION",
        c -> {
          Thread.sleep(5000);
          return null;
        });
    try (SceneValidationService runner = new SceneValidationService(reg, sdk, reports, 1, 4)) {
      assertEquals("VALIDATOR_TIMEOUT", runner.execute(t).checks.get(0).reasonCode);
    }
  }

  @Test
  public void durableDeadlineRestartAndPointLookup() {
    plan();
    EvidenceEvent e = LimitExample.evidence("deadline", "PASS");
    Receipt r = service.openCase(e.appId, e);
    now.addAndGet(31000);
    try (PlatformWorker restarted = new PlatformWorker(db, service)) {
      restarted.expireDue(now.get());
      assertEquals("MISSING", service.queryCase(e.appId, r.id).status);
    }
  }

  @Test
  public void rpcEndToEnd() {
    try {
      LimitExample.main(new String[0]);
    } catch (Exception e) {
      throw new AssertionError(e);
    }
  }

  @Test
  public void trafficGrayDoesNotAutomaticallyShadow() {
    TrafficPolicy p = new TrafficPolicy();
    TrafficPolicy.Decision d = p.decide("LIMIT_CHECK", "pin", TrafficPolicy.Mode.GRAY, 10000, 0);
    assertTrue(d.useCandidate);
    assertFalse(d.sample);
    assertFalse(d.runShadow);
  }

  @Test
  public void signedEnvelopeDetectsTampering() {
    SignedMessage s =
        Signatures.sign("app", "test-signing-key-1234", Collections.singletonMap("a", 1));
    assertTrue(Signatures.verify(s, "test-signing-key-1234"));
    s.body = "{}";
    assertFalse(Signatures.verify(s, "test-signing-key-1234"));
  }

  @Test
  public void concurrentFirstEvidenceAndDuplicateDeliveryAreIdempotent() throws Exception {
    plan();
    EvidenceEvent e = LimitExample.evidence("concurrent", "REJECT");
    ExecutorService threads = Executors.newFixedThreadPool(8);
    try {
      List<Future<Receipt>> receipts = new ArrayList<>();
      for (int i = 0; i < 16; i++)
        receipts.add(threads.submit(() -> service.submitEvidence(e.appId, e)));
      Set<String> ids = new HashSet<>();
      for (Future<Receipt> r : receipts) ids.add(r.get(10, TimeUnit.SECONDS).id);
      assertEquals(1, ids.size());
      assertEquals(2, service.queryCase(e.appId, ids.iterator().next()).tasks.size());
    } finally {
      threads.shutdownNow();
    }
  }

  @Test
  public void concurrentSideArrivalProducesSingleTask() throws Exception {
    ScenePlan p = LimitExample.plan("unused");
    p.validationType = ValidationType.PAIR_COMPARE;
    p.sources.put("BASELINE", p.appId);
    service.registerScene("admin", p);
    EvidenceEvent a = LimitExample.evidence("two-sides", "PASS"),
        b = LimitExample.evidence("two-sides", "PASS");
    a.side = "BASELINE";
    ExecutorService threads = Executors.newFixedThreadPool(2);
    try {
      Future<Receipt> x = threads.submit(() -> service.submitEvidence(p.appId, a));
      Future<Receipt> y = threads.submit(() -> service.submitEvidence(p.appId, b));
      assertEquals(x.get(10, TimeUnit.SECONDS).id, y.get(10, TimeUnit.SECONDS).id);
      CaseView cv = service.queryCase(p.appId, x.get().id);
      assertEquals(2, cv.results.size());
      assertEquals(2, cv.tasks.size());
    } finally {
      threads.shutdownNow();
    }
  }

  @Test
  public void competingPlatformWorkersDoNotClaimSameLease() throws Exception {
    DurableQueue q = new DurableQueue(db);
    db.tx(
        c -> {
          for (int i = 0; i < 50; i++) q.enqueue(c, "TEST", "test:" + i, "{}", 0);
          return null;
        });
    ExecutorService threads = Executors.newFixedThreadPool(2);
    try {
      Future<List<DurableQueue.Item>> a = threads.submit(() -> q.claim("TEST", 1, 50, 1000)),
          b = threads.submit(() -> q.claim("TEST", 1, 50, 1000));
      Set<String> ids = new HashSet<>();
      for (DurableQueue.Item item : a.get()) assertTrue(ids.add(item.id));
      for (DurableQueue.Item item : b.get()) assertTrue(ids.add(item.id));
      assertEquals(50, ids.size());
    } finally {
      threads.shutdownNow();
    }
  }

  @Test
  public void expiredPlatformWorkLeaseRecoversAndOldAckIsIgnored() {
    DurableQueue q = new DurableQueue(db);
    db.tx(
        c -> {
          q.enqueue(c, "TEST", "lease-test", "{}", 0);
          return null;
        });
    DurableQueue.Item old = q.claim("TEST", 1, 1, 10).get(0);
    assertTrue(q.claim("TEST", 5, 1, 10).isEmpty());
    DurableQueue.Item retry = q.claim("TEST", 20, 1, 10).get(0);
    q.complete(old);
    assertEquals(1, q.count("PENDING"));
    q.complete(retry);
    assertEquals(1, q.count("DONE"));
  }

  @Test
  public void earlyAndDuplicateDeadlineDoesNotChangeOutcomeSequence() {
    plan();
    EvidenceEvent e = LimitExample.evidence("deadline-repeat", "PASS");
    String id = service.openCase(e.appId, e).id;
    service.expireCase(id, now.get());
    assertEquals("WAIT", service.queryCase(e.appId, id).status);
    now.addAndGet(31000);
    service.expireCase(id, now.get());
    long seq = service.queryCase(e.appId, id).eventSeq;
    service.expireCase(id, now.get());
    assertEquals(seq, service.queryCase(e.appId, id).eventSeq);
  }

  /** 不允许空回执、错误任务回执或无确认状态被误认为已回报。 */
  @Test
  public void directReportRequiresActualTransportAcknowledgement() {
    plan();
    ValidationTask task = submit("PASS").tasks.values().iterator().next().task;
    ValidationReport report = report(task, CheckStatus.PASS);
    rejects(503, () -> new ValidationReportClient(r -> null).report(report));
    rejects(
        503,
        () -> new ValidationReportClient(r -> new Receipt("other", "ACCEPTED")).report(report));
    rejects(
        503, () -> new ValidationReportClient(r -> new Receipt(r.taskId, "QUEUED")).report(report));
    rejects(
        403,
        () ->
            new ValidationReportClient(
                    r -> {
                      throw new ProtocolException(403, "Forbidden");
                    })
                .report(report));
    for (String status : Arrays.asList("ACCEPTED", "DUPLICATE", "STALE", "BROKER_ACCEPTED")) {
      assertEquals(
          status,
          new ValidationReportClient(r -> new Receipt(r.taskId, status)).report(report).status);
    }
  }

  @Test
  public void manualReportSendsDirectlyWithoutDatabase() {
    plan();
    CaseView cv = submit("PASS");
    ValidationTask t = cv.tasks.values().iterator().next().task;
    Database sdk = database();
    ValidationReportClient manual =
        new ValidationReportClient(r -> service.reportValidation(t.principal, r));
    assertEquals("ACCEPTED", manual.report(report(t, CheckStatus.PASS)).status);
    assertNotNull(service.queryCase(cv.appId, cv.caseId).tasks.get(t.taskId).report);
  }

  @Test
  public void fileDatabaseSurvivesNewServiceInstance() throws Exception {
    java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("validation-restart");
    String url = "jdbc:h2:" + dir.resolve("platform");
    Database first = Database.driver(url, "sa", "");
    first.initialize("/schema.sql");
    ValidationService a = new ValidationService(first);
    a.registerScene("admin", LimitExample.plan("unused"));
    EvidenceEvent e = LimitExample.evidence("persist", "REJECT");
    String id = a.submitEvidence(e.appId, e).id;
    ValidationService b = new ValidationService(Database.driver(url, "sa", ""));
    assertEquals(2, b.queryCase(e.appId, id).tasks.size());
    java.nio.file.Files.deleteIfExists(dir.resolve("platform.mv.db"));
    java.nio.file.Files.deleteIfExists(dir.resolve("platform.trace.db"));
    java.nio.file.Files.delete(dir);
  }
}
