package io.reconcile;

import static org.junit.Assert.*;

import com.fasterxml.jackson.databind.JsonNode;
import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.http.HttpJsonClient;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.support.Json;
import io.reconcile.designer.DesignService;
import io.reconcile.designer.model.DesignModels.*;
import io.reconcile.engine.operator.RuleOperatorRegistry;
import io.reconcile.sdk.capture.DeliveryOptions;
import io.reconcile.server.ServerApplication;
import io.reconcile.server.model.ManagedDesignModels.*;
import io.reconcile.server.service.ManagedDesignService;
import io.reconcile.server.service.ValidationService;
import io.reconcile.spring.config.CollectionOptions;
import io.reconcile.spring.config.CollectionOptionsLoader;
import io.reconcile.store.Database;
import io.reconcile.store.entity.ManagedRows.*;
import io.reconcile.store.mapper.ManagedMapper;
import io.reconcile.store.repository.RelationalStore;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.*;
import java.util.concurrent.*;
import org.junit.*;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.core.io.ByteArrayResource;

/** 真实MyBatis存储与HTTP管理闭环，验证并发、发布隔离、停用边界和可重复导出。 */
public class ManagedConfigTest {
  private Database db;
  private ValidationService validation;
  private ManagedDesignService management;
  private String url;

  @Before
  public void setup() {
    url = "jdbc:h2:mem:managed-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
    db = Database.driver(url, "sa", "");
    db.initialize("/schema.sql");
    validation = new ValidationService(db);
    management = new ManagedDesignService(db, validation);
  }

  private Design design() {
    try (Scanner s =
        new Scanner(getClass().getResourceAsStream("/designs/limit.json"), "UTF-8")
            .useDelimiter("\\A")) {
      return Json.read(s.next(), Design.class);
    }
  }

  private Preview preview(Design d) {
    Preview p = new DesignService(new RuleOperatorRegistry(), Collections.emptyMap()).preview(d);
    assertTrue(p.errors.toString(), p.valid);
    return p;
  }

  private Save save(Design d, long revision) {
    Save s = new Save();
    s.appId = d.plan.appId;
    s.sceneId = d.plan.sceneId;
    s.design = d;
    s.expectedRevision = revision;
    s.title = "限额限次";
    s.owner = "limit-owner";
    s.description = "验证限额限次判断";
    return s;
  }

  private Change change(Detail d) {
    Change c = new Change();
    c.appId = d.scene.appId;
    c.sceneId = d.scene.sceneId;
    c.expectedRevision = d.scene.revision;
    return c;
  }

  private Detail publish(Detail d) {
    Change c = change(d);
    Design saved = management.forPublish("admin", c);
    return management.publish("admin", c, saved, preview(saved));
  }

  private Export export(Detail... details) {
    Export e = new Export();
    for (Detail d : details) {
      Key k = new Key();
      k.appId = d.scene.appId;
      k.sceneId = d.scene.sceneId;
      e.scenes.add(k);
    }
    return e;
  }

  private interface CheckedAction {
    void run() throws Exception;
  }

  private void rejected(int status, CheckedAction action) {
    try {
      action.run();
      fail("expected " + status);
    } catch (ProtocolException e) {
      assertEquals(status, e.status);
    } catch (Exception e) {
      throw new AssertionError(e);
    }
  }

  private Detail state(Detail d, String status) {
    State s = new State();
    s.appId = d.scene.appId;
    s.sceneId = d.scene.sceneId;
    s.expectedRevision = d.scene.revision;
    s.status = status;
    return management.state("admin", s);
  }

  private EvidenceEvent event(Detail d, String side, String match) {
    EvidenceEvent e = new EvidenceEvent();
    e.eventId = UUID.randomUUID().toString();
    e.appId = d.scene.appId;
    e.sceneId = d.scene.sceneId;
    e.planId = d.scene.publishedPlanId;
    e.runId = "default";
    e.stage = "CALCULATION";
    e.side = side;
    e.matchKey = match;
    e.observedAt = 100;
    e.input = Json.tree(Collections.singletonMap("requestedTimes", 1));
    e.result = Json.read("{\"allowed\":true}", JsonNode.class);
    e.evidence = Json.read("{\"usedTimes\":4,\"limitTimes\":5}", JsonNode.class);
    return e;
  }

  /** 保存、发布与多场景下载均保留上下文通道，冲突必须拒绝。 */
  @Test
  public void propagationSurvivesPublishAndMergesAcrossScenes() throws Exception {
    Design first = design();
    io.reconcile.sdk.context.PropagationOptions.Channel channel =
        new io.reconcile.sdk.context.PropagationOptions.Channel();
    channel.mode = io.reconcile.sdk.context.PropagationOptions.Mode.EXPLICIT;
    channel.scenes.add(first.plan.sceneId);
    first.propagation.channels.put("limit-rpc", channel);
    Detail a = publish(management.save("admin", save(first, 0)));
    Design second = design();
    second.plan.sceneId = "LIMIT_CHECK_OTHER";
    second.plan.planId = "other-plan";
    second.points.forEach(p -> p.binding.bindingId = "other-" + p.binding.bindingId);
    second.propagation.channels.put("other-rpc", channel);
    Detail b = publish(management.save("admin", save(second, 0)));
    JsonNode combined = management.download("admin", export(a, b)).reconcile;
    CollectionOptions loaded =
        CollectionOptionsLoader.load(new ByteArrayResource(Json.write(combined).getBytes("UTF-8")));
    assertEquals(2, loaded.propagation.channels.size());
    assertEquals(
        io.reconcile.sdk.context.PropagationOptions.Mode.EXPLICIT,
        loaded.propagation.channels.get("limit-rpc").mode);
    second = Json.copy(b.design, Design.class);
    second.plan.planId = "other-plan-next";
    second.propagation.channels.put(
        "limit-rpc", new io.reconcile.sdk.context.PropagationOptions.Channel());
    Detail conflict = publish(management.save("admin", save(second, b.scene.revision)));
    rejected(409, () -> management.download("admin", export(a, conflict)));
  }

  @Test
  public void exactDraftRoundTripAndReopenWithFlatFields() {
    Design d = design();
    io.reconcile.sdk.context.PropagationOptions.Channel channel =
        new io.reconcile.sdk.context.PropagationOptions.Channel();
    channel.mode = io.reconcile.sdk.context.PropagationOptions.Mode.EXPLICIT;
    channel.scenes.add(d.plan.sceneId);
    d.propagation.channels.put("limit-rpc", channel);
    d.deliveryMode = DeliveryOptions.DeliveryMode.SYNC;
    d.overflowPolicy = DeliveryOptions.OverflowPolicy.CALLER_RUNS;
    d.workerThreads = 3;
    d.queueCapacity = 123;
    d.sendTimeoutMs = 987;
    d.shutdownTimeoutMs = 321;
    d.points.get(0).binding.observedAtPath = "/args/0/observedAt";
    d.points.get(0).method = "io.example.Limit#old(java.lang.String)";
    d.plan.checks.get(0).params =
        Json.read("{\"script\":\"return true\",\"nested\":{\"value\":9}}", JsonNode.class);
    d.plan.checks.get(1).params = Json.read("{\"script\":null}", JsonNode.class);
    d.plan.checks.get(2).params = null;
    Fixture f = new Fixture();
    f.name = "次数边界";
    f.samples.put("CANDIDATE", d.points.get(1).sample);
    f.expected.put("TIMES_CORRECT", CheckStatus.PASS);
    d.fixtures.add(f);
    Detail saved = management.save("admin", save(d, 0));
    assertEquals(Json.digest(d), Json.digest(saved.design));
    assertNull(saved.scene.publishedKey);
    assertTrue(saved.unpublishedChanges);
    Database reopened = Database.driver(url, "sa", "");
    Detail loaded =
        new ManagedDesignService(reopened, new ValidationService(reopened))
            .get("admin", change(saved));
    assertEquals(Json.digest(d), Json.digest(loaded.design));
    ManagedMapper mapper = db.mapper(ManagedMapper.class);
    db.read(
        c -> {
          DesignRow root = mapper.design(saved.scene.draftKey);
          assertEquals("SYNC", root.deliveryMode);
          assertEquals(123, root.queueCapacity);
          assertNull(root.reconcileJson);
          assertEquals("return true", mapper.rules(root.designKey).get(0).scriptContent);
          assertFalse(
              Json.read(mapper.rules(root.designKey).get(0).expressionJson, JsonNode.class)
                  .has("script"));
          assertEquals("/args/0/observedAt", mapper.captures(root.designKey).get(0).observedAtPath);
          return null;
        });
  }

  @Test
  public void publishDraftEditAndHistoryRestoreKeepFrozenArtifact() throws Exception {
    Detail first = management.save("admin", save(design(), 0));
    Detail released = publish(first);
    assertFalse(released.unpublishedChanges);
    JsonNode original = management.download("admin", export(released)).reconcile;
    Design edit = Json.copy(released.design, Design.class);
    edit.sampleRate = .7;
    edit.plan.evidenceTimeoutMs++;
    Detail saved = management.save("admin", save(edit, released.scene.revision));
    assertEquals("ACTIVE", saved.scene.status);
    assertTrue(saved.unpublishedChanges);
    assertEquals(original, management.download("admin", export(saved)).reconcile);
    rejected(409, () -> publish(saved));
    assertEquals(saved.scene.revision, management.get("admin", change(saved)).scene.revision);
    Restore r = new Restore();
    r.appId = saved.scene.appId;
    r.sceneId = saved.scene.sceneId;
    r.expectedRevision = saved.scene.revision;
    r.historyRevision = first.scene.revision;
    Detail restored = management.restore("admin", r);
    assertEquals(original, management.download("admin", export(restored)).reconcile);
    assertEquals(released.scene.publishedKey, restored.scene.publishedKey);
    assertEquals(.1, restored.design.sampleRate, 0);
    History h = new History();
    h.appId = r.appId;
    h.sceneId = r.sceneId;
    assertEquals(4, management.history("admin", h).size());
    r.historyRevision = released.scene.revision;
    JsonNode artifact = Json.tree(management.historical("admin", r)).path("reconcile");
    assertEquals(original, artifact);
    CollectionOptions config =
        CollectionOptionsLoader.load(new ByteArrayResource(Json.write(original).getBytes("UTF-8")));
    assertEquals(2, config.bindings.size());
    assertEquals(.1, config.bindings.get(0).sampleRate, 0);
  }

  @Test
  public void newPlanPublishesAtomicallyAndStalePreviewCannotCommit() {
    Detail r = publish(management.save("admin", save(design(), 0)));
    Design d = r.design;
    d.plan.planId = "limit-next";
    d.plan.evidenceTimeoutMs = 60000;
    Detail draft = management.save("admin", save(d, r.scene.revision));
    Change stale = change(draft);
    Design checked = management.forPublish("admin", stale);
    Preview p = preview(checked);
    draft.design.sampleRate = .8;
    Detail latest = management.save("admin", save(draft.design, draft.scene.revision));
    rejected(409, () -> management.publish("admin", stale, checked, p));
    db.read(
        c -> {
          assertNull(
              new RelationalStore(db)
                  .plan(Json.digest(Arrays.asList(d.plan.appId, d.plan.sceneId, "limit-next"))));
          return null;
        });
    Detail published = publish(latest);
    assertEquals("limit-next", published.scene.publishedPlanId);
    assertEquals(
        .8,
        management
            .download("admin", export(published))
            .reconcile
            .at("/bindings/0/sampleRate")
            .asDouble(),
        0);
  }

  @Test
  public void pauseOfflineRejectNewCasesButAllowExistingAndDuplicates() {
    Detail active = publish(management.save("admin", save(design(), 0)));
    EvidenceEvent baseline = event(active, "BASELINE", "before-pause");
    validation.submitEvidence("trade-source", baseline);
    Detail paused = state(active, "PAUSED");
    assertEquals(
        0,
        management
            .download("admin", export(paused))
            .reconcile
            .at("/bindings/0/sampleRate")
            .asDouble(),
        0);
    rejected(
        409,
        () -> validation.submitEvidence("trade-source", event(active, "BASELINE", "new-case")));
    assertEquals("DUPLICATE", validation.submitEvidence("trade-source", baseline).status);
    assertEquals(
        "ACCEPTED",
        validation.submitEvidence("trade-source", event(active, "CANDIDATE", "before-pause"))
            .status);
    Detail stillPaused = publish(paused);
    assertEquals("PAUSED", stillPaused.scene.status);
    Detail resumed = state(stillPaused, "ACTIVE");
    assertEquals(
        "ACCEPTED",
        validation.submitEvidence("trade-source", event(active, "BASELINE", "before-offline"))
            .status);
    Detail offline = state(resumed, "OFFLINE");
    assertEquals(
        "ACCEPTED",
        validation.submitEvidence("trade-source", event(active, "CANDIDATE", "before-offline"))
            .status);
    rejected(409, () -> state(offline, "ACTIVE"));
    rejected(409, () -> management.save("admin", save(offline.design, offline.scene.revision)));
    rejected(
        409, () -> validation.openCase("trade-source", event(active, "BASELINE", "after-offline")));
  }

  @Test
  public void legacyPlansStillAcceptTrafficAndPublishedRouteIsManaged() {
    Design d = design();
    Preview p = preview(d);
    validation.registerScene("admin", p.plan);
    Detail fake = new Detail();
    fake.scene = new SceneRow();
    fake.scene.appId = d.plan.appId;
    fake.scene.sceneId = d.plan.sceneId;
    fake.scene.publishedPlanId = d.plan.planId;
    assertEquals(
        "ACCEPTED",
        validation.submitEvidence("trade-source", event(fake, "BASELINE", "legacy")).status);
    Detail published = management.publishLegacy("admin", d, p);
    assertEquals("ACTIVE", published.scene.status);
    assertEquals(1, management.list("admin", new Query()).items.size());
    d.sampleRate = .7;
    rejected(409, () -> management.publishLegacy("admin", d, preview(d)));
  }

  @Test
  public void concurrentEditorsCannotOverwriteAndListPaginates() throws Exception {
    Detail first = management.save("admin", save(design(), 0));
    ExecutorService executor = Executors.newFixedThreadPool(2);
    CountDownLatch start = new CountDownLatch(1);
    try {
      List<Future<Boolean>> futures = new ArrayList<>();
      for (int i = 0; i < 2; i++) {
        final int index = i;
        futures.add(
            executor.submit(
                () -> {
                  start.await();
                  Design d = Json.copy(first.design, Design.class);
                  d.sampleRate = .2 + index * .1;
                  try {
                    management.save("admin", save(d, first.scene.revision));
                    return true;
                  } catch (ProtocolException e) {
                    assertEquals(409, e.status);
                    return false;
                  }
                }));
      }
      start.countDown();
      int success = 0;
      for (Future<Boolean> f : futures) if (f.get(10, TimeUnit.SECONDS)) success++;
      assertEquals(1, success);
    } finally {
      executor.shutdownNow();
    }
    for (int i = 0; i < 4; i++) {
      Design d = design();
      d.plan.sceneId = "LIMIT_" + i;
      management.save("admin", save(d, 0));
    }
    Query q = new Query();
    q.appId = "trade-source";
    q.limit = 2;
    Set<String> keys = new HashSet<>();
    Page page;
    do {
      page = management.list("admin", q);
      for (SceneRow s : page.items) assertTrue(keys.add(s.sceneKey));
      q.after = page.next;
    } while (q.after != null);
    assertEquals(5, keys.size());
    q.sceneId = "LIMIT_2";
    q.after = null;
    assertEquals(1, management.list("admin", q).items.size());
    q.appId = "unrelated";
    assertEquals(0, management.list("admin", q).items.size());
  }

  @Test
  public void copiedSceneIndependentAndMergeRejectsConflicts() {
    Detail a = publish(management.save("admin", save(design(), 0)));
    Copy copy = new Copy();
    copy.appId = a.scene.appId;
    copy.sceneId = a.scene.sceneId;
    copy.expectedRevision = a.scene.revision;
    copy.targetAppId = a.scene.appId;
    copy.targetSceneId = "LIMIT_COPY";
    copy.targetPlanId = "copy-plan";
    Detail b = management.copy("admin", copy);
    assertNull(b.scene.publishedKey);
    assertEquals("DRAFT", b.scene.status);
    assertNotEquals(
        a.design.points.get(0).binding.bindingId, b.design.points.get(0).binding.bindingId);
    b = publish(b);
    assertEquals(4, management.download("admin", export(a, b)).reconcile.path("bindings").size());
    rejected(409, () -> management.copy("admin", copy));
    b.design.queueCapacity++;
    Detail edited = management.save("admin", save(b.design, b.scene.revision));
    Detail changed = publish(edited);
    rejected(409, () -> management.download("admin", export(a, changed)));
    assertEquals(a.scene.publishedKey, management.get("admin", change(a)).scene.publishedKey);
  }

  @Test
  public void exportRequiresProducerAndDetectsMethodConflicts() {
    Design d = design();
    d.points.get(1).principal = "trade-target";
    d.points.get(0).method = "io.example.Limit#old(java.lang.String)";
    d.points.get(1).method = "io.example.Limit#candidate(java.lang.String)";
    Detail a = publish(management.save("admin", save(d, 0)));
    rejected(422, () -> management.download("admin", export(a)));
    Export one = export(a);
    one.producer = "trade-target";
    JsonNode artifact = management.download("admin", one).reconcile;
    assertEquals(1, artifact.path("bindings").size());
    assertEquals("CANDIDATE", artifact.at("/bindings/0/side").asText());
    assertEquals(1, artifact.path("methods").size());
    Copy c = new Copy();
    c.appId = a.scene.appId;
    c.sceneId = a.scene.sceneId;
    c.expectedRevision = a.scene.revision;
    c.targetAppId = a.scene.appId;
    c.targetSceneId = "METHOD_COPY";
    c.targetPlanId = "method-copy";
    Detail b = publish(management.copy("admin", c));
    Export combined = export(a, b);
    combined.producer = "trade-source";
    rejected(409, () -> management.download("admin", combined));
  }

  @Test
  public void storageFailureRollsBackPlanAndHistory() {
    Detail first = management.save("admin", save(design(), 0));
    Change c = change(first);
    char[] text = new char[1025];
    Arrays.fill(text, 'x');
    c.note = new String(text);
    Design d = management.forPublish("admin", c);
    Preview p = preview(d);
    try {
      management.publish("admin", c, d, p);
      fail();
    } catch (IllegalArgumentException expected) {
    }
    assertNull(management.get("admin", change(first)).scene.publishedKey);
    assertEquals(1, management.get("admin", change(first)).scene.revision);
    db.read(
        connection -> {
          assertNull(
              new RelationalStore(db)
                  .plan(Json.digest(Arrays.asList(d.plan.appId, d.plan.sceneId, d.plan.planId))));
          return null;
        });
  }

  @Test
  public void httpManagementPermissionsPersistenceAndPublication() throws Exception {
    try (ServletWebServerApplicationContext context =
        (ServletWebServerApplicationContext)
            new SpringApplicationBuilder(ServerApplication.class)
                .run(
                    "--server.port=0",
                    "--server.address=127.0.0.1",
                    "--validation.server.jdbc-url=jdbc:h2:mem:http-managed-"
                        + UUID.randomUUID()
                        + ";DB_CLOSE_DELAY=-1",
                    "--validation.server.tokens.admin=managed-admin-test-token",
                    "--validation.server.tokens.app=managed-app-test-token")) {
      String base = "http://127.0.0.1:" + context.getWebServer().getPort();
      HttpJsonClient admin = new HttpJsonClient(base, "managed-admin-test-token", 20000);
      HttpJsonClient app = new HttpJsonClient(base, "managed-app-test-token", 2000);
      HttpURLConnection asset =
          (HttpURLConnection)
              new URL(base + "/studio/src/features/management/page.js").openConnection();
      assertEquals(200, asset.getResponseCode());
      asset.disconnect();
      for (String route :
          Arrays.asList(
              "list",
              "get",
              "save",
              "publish",
              "copy",
              "state",
              "history",
              "historical",
              "restore",
              "download",
              "plan")) {
        HttpURLConnection unauth =
            (HttpURLConnection) new URL(base + "/designer/scenes/" + route).openConnection();
        unauth.setRequestMethod("POST");
        assertEquals(401, unauth.getResponseCode());
        unauth.disconnect();
        rejected(
            403,
            () -> app.post("/designer/scenes/" + route, Collections.emptyMap(), JsonNode.class));
      }
      Detail draft = admin.post("/designer/scenes/save", save(design(), 0), Detail.class);
      assertEquals("DRAFT", draft.scene.status);
      assertEquals(1, admin.post("/designer/scenes/list", new Query(), Page.class).items.size());
      Design bad = Json.copy(draft.design, Design.class);
      bad.plan.checks.clear();
      Detail invalid =
          admin.post("/designer/scenes/save", save(bad, draft.scene.revision), Detail.class);
      rejected(422, () -> admin.post("/designer/scenes/publish", change(invalid), Detail.class));
      Detail valid =
          admin.post("/designer/scenes/save", save(design(), invalid.scene.revision), Detail.class);
      Detail published = admin.post("/designer/scenes/publish", change(valid), Detail.class);
      assertEquals("ACTIVE", published.scene.status);
      Artifact download =
          admin.post("/designer/scenes/download", export(published), Artifact.class);
      assertEquals(2, download.reconcile.path("bindings").size());
      assertEquals(
          4,
          admin
              .post("/designer/scenes/plan", export(published).scenes.get(0), ScenePlan.class)
              .checks
              .size());
      State pause = new State();
      pause.appId = published.scene.appId;
      pause.sceneId = published.scene.sceneId;
      pause.expectedRevision = published.scene.revision;
      pause.status = "PAUSED";
      admin.post("/designer/scenes/state", pause, Detail.class);
      assertEquals(
          0,
          admin
              .post("/designer/scenes/download", export(published), Artifact.class)
              .reconcile
              .at("/bindings/0/sampleRate")
              .asDouble(),
          0);
    }
  }

  @Test
  public void additiveMigrationPreservesExistingData() {
    db.initialize("/migration-config-management-h2.sql");
    Detail d = management.save("admin", save(design(), 0));
    db.initialize("/migration-config-management-h2.sql");
    assertEquals(Json.digest(d.design), Json.digest(management.get("admin", change(d)).design));
    Database mysql =
        Database.driver(
            "jdbc:h2:mem:mysql-managed-" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE",
            "sa",
            "");
    mysql.initialize("/schema-mysql.sql");
    mysql.initialize("/migration-config-management-mysql.sql");
  }
}
