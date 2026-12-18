package io.reconcile;

import static org.junit.Assert.*;

import io.reconcile.api.model.Models.*;
import io.reconcile.api.security.TenantContext;
import io.reconcile.api.support.Json;
import io.reconcile.remotecompat.LimitExample;
import io.reconcile.server.lifecycle.*;
import io.reconcile.server.monitoring.PlatformMetrics;
import io.reconcile.server.schedule.SchedulingMode;
import io.reconcile.server.service.ValidationService;
import io.reconcile.store.*;
import io.reconcile.store.archive.*;
import io.reconcile.store.entity.CaseRecord;
import io.reconcile.store.mapper.CaseMapper;
import io.reconcile.store.queue.DurableQueue;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.*;
import org.junit.rules.TemporaryFolder;

/** 隔离H2和临时归档目录验证真实采集、归档、历史回读、幂等、失败保护及有界超时补偿。 */
public class LifecycleTest {
  /** 每个测试独立且自动清理目录，绝不连接用户数据库。 */
  @Rule public TemporaryFolder temporary = new TemporaryFolder();
  /** 装配启用归档但短保留期的测试配置；运行时钟仍显式推进。 */
  private LifecycleProperties policy() {
    LifecycleProperties p = new LifecycleProperties();
    p.setEnabled(true);
    p.setSuccessRetentionMs(1000);
    p.setResolvedRetentionMs(1000);
    p.setMissingRetentionMs(1000);
    return p;
  }
  /** 一次完整终态轮转；生产每轮之间有固定延迟。 */
  private int cycle(LifecycleService s, long now) {
    int n = 0;
    for (int i = 0; i < 7; i++) n += s.runOnce(now);
    return n;
  }
  /** 新建平台测试夹具和归档实现。 */
  private PlatformTest setup(ArchiveStorage storage) {
    PlatformTest p = new PlatformTest();
    p.setup();
    p.db.configureArchive(storage, "default");
    p.plan();
    return p;
  }
  /** 创建文件存储，限制与生产默认一致。 */
  private FileArchiveStorage files() throws Exception {
    return new FileArchiveStorage(temporary.newFolder().toPath(), 8388608, 104857600);
  }
  /** 校验在线大字段确实已清空，而列表索引和去重元数据仍保留。 */
  private int count(Database db, String query) {
    return db.read(
        c -> {
          try (java.sql.ResultSet r = c.createStatement().executeQuery(query)) {
            r.next();
            return r.getInt(1);
          }
        });
  }
  /** 多实例按段归档，查询和历史不丢值；重复采集和报告继续返回DUPLICATE。 */
  @Test
  public void archiveHydratesHistoryAndPreservesIdempotency() throws Exception {
    PlatformTest p = setup(files());
    EvidenceEvent event = LimitExample.evidence("archive-idem", "PASS");
    Receipt receipt = p.service.submitEvidence(event.appId, event);
    CaseView first = p.service.queryCase(event.appId, receipt.id);
    p.all(first, CheckStatus.PASS);
    CaseView second = p.submit("PASS");
    p.all(second, CheckStatus.PASS);
    String before = Json.write(p.service.queryCase(event.appId, receipt.id).results);
    String history = Json.write(p.service.outcomes("admin", 0, 500));
    LifecycleService archive = new LifecycleService(p.db, policy(), PlatformMetrics.DISABLED);
    long now = p.now.get() + 2000;
    assertEquals(2, cycle(archive, now));
    CaseView loaded = p.service.queryCase(event.appId, receipt.id);
    assertEquals(now, loaded.archivedAt);
    assertEquals(before, Json.write(loaded.results));
    for (TaskState t : loaded.tasks.values()) assertNotNull(t.report);
    assertEquals(
        0, count(p.db, "SELECT COUNT(*) FROM validation_evidence WHERE result_json IS NOT NULL"));
    assertEquals(1, count(p.db, "SELECT COUNT(DISTINCT archive_key) FROM validation_case"));
    assertEquals("DUPLICATE", p.service.submitEvidence(event.appId, event).status);
    for (TaskState t : loaded.tasks.values())
      assertEquals("DUPLICATE", p.service.reportValidation(t.task.principal, t.report).status);
    java.util.List<com.fasterxml.jackson.databind.JsonNode> after =
        p.service.outcomes("admin", 0, 500);
    for (com.fasterxml.jackson.databind.JsonNode n : after)
      ((com.fasterxml.jackson.databind.node.ObjectNode) n.get("outcome")).put("archivedAt", 0);
    assertEquals(history, Json.write(after));
    assertEquals(0, cycle(archive, now + 1000));
  }
  /** 未处理异常不归档，关闭后需再等待保留期；归档后仍可重新标记为OPEN且证据可读。 */
  @Test
  public void openFindingProtectedThenClosedAndReadable() throws Exception {
    PlatformTest p = setup(files());
    CaseView cv = p.submit("PASS");
    p.all(cv, CheckStatus.FAIL);
    LifecycleService archive = new LifecycleService(p.db, policy(), PlatformMetrics.DISABLED);
    assertEquals(0, cycle(archive, p.now.get() + 2000));
    Handling h = new Handling();
    h.caseId = cv.caseId;
    h.resolution = "EXPECTED";
    h.note = "已核实差异属于预期";
    p.service.handleFinding(cv.appId, h);
    // 第一轮已越过候选，下一轮空页重置游标。
    assertEquals(0, cycle(archive, p.now.get() + 500));
    assertEquals(1, cycle(archive, p.now.get() + 2000));
    h.resolution = "OPEN";
    h.note = "重新排查";
    p.service.handleFinding(cv.appId, h);
    assertEquals("OPEN", p.service.queryFinding(cv.appId, cv.caseId).resolution);
    assertFalse(p.service.queryCase(cv.appId, cv.caseId).results.isEmpty());
  }
  /** 写入或回读校验失败不清空字段、不登记归档。 */
  @Test
  public void failedArchiveNeverDeletesHotPayload() throws Exception {
    for (boolean writeFails : new boolean[] {true, false}) {
      ArchiveStorage broken =
          new ArchiveStorage() {
            public List<ArchivePointer> writeBatch(String n, List<byte[]> b) {
              if (writeFails) throw new IllegalStateException("disk unavailable");
              return Collections.singletonList(new ArchivePointer());
            }

            public byte[] read(String n, ArchivePointer p) {
              return new byte[] {1};
            }
          };
      PlatformTest p = setup(broken);
      CaseView cv = p.submit("PASS");
      p.all(cv, CheckStatus.PASS);
      try {
        cycle(new LifecycleService(p.db, policy(), PlatformMetrics.DISABLED), p.now.get() + 2000);
        fail();
      } catch (IllegalStateException expected) {
      }
      assertEquals(0, p.service.queryCase(cv.appId, cv.caseId).archivedAt);
      assertEquals(
          1, count(p.db, "SELECT COUNT(*) FROM validation_evidence WHERE result_json IS NOT NULL"));
    }
  }
  /** 归档写入期间异常被重新打开，锁内复核必须取消清空。 */
  @Test
  public void concurrentReopenKeepsHotEvidence() throws Exception {
    FileArchiveStorage delegate = files();
    PlatformTest[] holder = new PlatformTest[1];
    String[] id = new String[1];
    ArchiveStorage racing =
        new ArchiveStorage() {
          public List<ArchivePointer> writeBatch(String n, List<byte[]> b) {
            List<ArchivePointer> result = delegate.writeBatch(n, b);
            Handling h = new Handling();
            h.caseId = id[0];
            h.resolution = "OPEN";
            h.note = "并发重新打开";
            holder[0].service.handleFinding("admin", h);
            return result;
          }

          public byte[] read(String n, ArchivePointer p) {
            return delegate.read(n, p);
          }
        };
    PlatformTest p = setup(racing);
    holder[0] = p;
    CaseView cv = p.submit("PASS");
    id[0] = cv.caseId;
    p.all(cv, CheckStatus.FAIL);
    Handling h = new Handling();
    h.caseId = cv.caseId;
    h.resolution = "EXPECTED";
    h.note = "第一次关闭";
    p.service.handleFinding("admin", h);
    assertEquals(
        0,
        cycle(new LifecycleService(p.db, policy(), PlatformMetrics.DISABLED), p.now.get() + 2000));
    assertEquals(
        1, count(p.db, "SELECT COUNT(*) FROM validation_evidence WHERE result_json IS NOT NULL"));
  }
  /** 已归档的缺边实例不接受新侧，复验使用新runId；已有事件仍幂等。 */
  @Test
  public void missingCaseSealedAfterExplicitClosure() throws Exception {
    PlatformTest p = setup(files());
    ScenePlan plan = LimitExample.plan("http://127.0.0.1:9999");
    plan.planId = "pair";
    plan.validationType = ValidationType.PAIR_COMPARE;
    plan.sources.put("BASELINE", "trade-source");
    p.service.registerScene("admin", plan);
    EvidenceEvent e = LimitExample.evidence("missing", "PASS");
    e.planId = "pair";
    Receipt r = p.service.submitEvidence(e.appId, e);
    CaseView cv = p.service.queryCase(e.appId, r.id);
    p.service.expireCase(cv.caseId, cv.deadlineAt);
    Handling h = new Handling();
    h.caseId = cv.caseId;
    h.resolution = "IGNORED";
    h.note = "已确认不再等待原批次";
    p.service.handleFinding("admin", h);
    assertEquals(
        1,
        cycle(new LifecycleService(p.db, policy(), PlatformMetrics.DISABLED), p.now.get() + 2000));
    assertEquals("DUPLICATE", p.service.submitEvidence(e.appId, e).status);
    e.eventId = "late-other-side";
    e.side = "BASELINE";
    p.rejects(409, () -> p.service.submitEvidence(e.appId, e));
  }
  /** 超时补偿独立开关、宽限和单轮额度；无需MQ实际到达也可将仍WAIT任务认定超时。 */
  @Test
  public void compensationBoundedAndDelayedInRocketMode() throws Exception {
    PlatformTest p = new PlatformTest();
    p.setup();
    p.service = new ValidationService(p.db, p.now::get, SchedulingMode.ROCKETMQ);
    p.plan();
    CaseView cv = p.submit("PASS");
    LifecycleProperties policy = policy();
    policy.setCompensationBatchSize(1);
    policy.setCompensationGraceMs(1000);
    DeadlineCompensator worker =
        new DeadlineCompensator(p.db, p.service, policy, PlatformMetrics.DISABLED);
    long due = cv.tasks.values().stream().mapToLong(t -> t.task.deadlineAt).max().getAsLong();
    assertEquals(0, worker.runOnce(due + 1000));
    policy.setCompensationEnabled(true);
    assertEquals(0, worker.runOnce(Math.min(due, cv.deadlineAt) - 1));
    assertTrue(worker.runOnce(due + 1000) <= 2);
    assertEquals(1, count(p.db, "SELECT COUNT(*) FROM validation_task WHERE status='TIMEOUT'"));
    worker.runOnce(due + 1000);
    assertEquals(2, count(p.db, "SELECT COUNT(*) FROM validation_task WHERE status='TIMEOUT'"));
    assertEquals("ERROR", p.service.queryCase(cv.appId, cv.caseId).status);
    assertEquals(0, worker.runOnce(due + 1000));
  }
  /** 完成状态及时停止尚未领取的到期调度，保留DONE供后续批量回收。 */
  @Test
  public void completedCaseLeavesActiveScheduling() throws Exception {
    PlatformTest p = setup(files());
    CaseView cv = p.submit("PASS");
    DurableQueue q = new DurableQueue(p.db);
    assertTrue(q.count("PENDING") > 0);
    p.all(cv, CheckStatus.PASS);
    assertEquals(0, q.count("PENDING"));
    assertTrue(q.count("DONE") > 0);
  }
  /** 冷存储路径和校验失败必须报错；可信命名空间防止同实例编号跨租户串读。 */
  @Test
  public void fileArchiveIntegrityAndTenantBoundary() throws Exception {
    FileArchiveStorage s = files();
    byte[] data = "snapshot".getBytes(java.nio.charset.StandardCharsets.UTF_8);
    ArchivePointer p = s.writeBatch("tenant-a", Arrays.asList(data)).get(0);
    assertArrayEquals(data, s.read("tenant-a", p));
    try {
      s.read("tenant-b", p);
      fail();
    } catch (IllegalStateException expected) {
    }
    p.digest = "broken";
    try {
      s.read("tenant-a", p);
      fail();
    } catch (IllegalStateException expected) {
    }
    p.key = "../../outside.jsonl";
    try {
      s.read("tenant-a", p);
      fail();
    } catch (IllegalStateException expected) {
    }
  }
  /** 归档默认关闭及非法容量保护；调用方不能用负保留期触发立即清空。 */
  @Test
  public void disabledAndInvalidConfiguration() throws Exception {
    PlatformTest p = setup(files());
    CaseView cv = p.submit("PASS");
    p.all(cv, CheckStatus.PASS);
    LifecycleProperties options = new LifecycleProperties();
    assertEquals(
        0,
        cycle(
            new LifecycleService(p.db, options, PlatformMetrics.DISABLED),
            p.now.get() + 1000000000));
    options.setBatchSize(0);
    try {
      options.validate();
      fail();
    } catch (IllegalArgumentException expected) {
    }
  }
  /** 热数据保留期、有效租约和死信保护独立生效，不为节约空间丢掉待排查数据。 */
  @Test
  public void leasedAndDeadWorkPreventArchive() throws Exception {
    PlatformTest p = setup(files());
    CaseView cv = p.submit("PASS");
    p.all(cv, CheckStatus.PASS);
    p.db.tx(
        c -> {
          c.createStatement()
              .executeUpdate(
                  "UPDATE durable_work SET state='DEAD' WHERE case_id='" + cv.caseId + "'");
          return null;
        });
    assertEquals(
        0,
        cycle(new LifecycleService(p.db, policy(), PlatformMetrics.DISABLED), p.now.get() + 2000));
    p.db.tx(
        c -> {
          c.createStatement()
              .executeUpdate(
                  "UPDATE durable_work SET state='PENDING',lease_until="
                      + (p.now.get() + 99999)
                      + " WHERE case_id='"
                      + cv.caseId
                      + "'");
          return null;
        });
    assertEquals(
        0,
        cycle(new LifecycleService(p.db, policy(), PlatformMetrics.DISABLED), p.now.get() + 2000));
  }
  /** 归档文件按批次大小而非实例数封口，不会越过部署设定字节上限。 */
  @Test
  public void batchByteBoundIsEnforced() throws Exception {
    FileArchiveStorage s = new FileArchiveStorage(temporary.newFolder().toPath(), 1024, 1024);
    try {
      s.writeBatch("n", Arrays.asList(new byte[800], new byte[800]));
      fail();
    } catch (IllegalArgumentException expected) {
    }
  }

  /** 真实服务容器装配，隔离H2，归档关闭时仍配置回读存储且不启动迁移。 */
  @Test
  public void springApplicationWiresLifecycleWithoutTouchingLocalMysql() {
    try (org.springframework.context.ConfigurableApplicationContext context =
        new org.springframework.boot.builder.SpringApplicationBuilder(
                io.reconcile.server.ServerApplication.class)
            .web(org.springframework.boot.WebApplicationType.NONE)
            .run(
                "--spring.config.location=optional:classpath:/lifecycle-test-empty.yml",
                "--validation.server.jdbc-url=jdbc:h2:mem:"
                    + UUID.randomUUID()
                    + ";DB_CLOSE_DELAY=-1",
                "--validation.server.db-user=sa",
                "--validation.server.db-password=",
                "--validation.server.tokens.admin=lifecycle-admin-token-for-isolated-test",
                "--validation.server.initialize-schema=true",
                "--validation.server.schema=/schema.sql",
                "--validation.server.lifecycle.enabled=false",
                "--validation.server.lifecycle.compensation-enabled=false")) {
      assertNotNull(context.getBean(LifecycleConfiguration.Runtime.class));
      assertNotNull(context.getBean("platformDatabase", Database.class).archiveStorage());
    }
  }
  /** 归档按租户数据库路由，两个租户即使实例编号相同也不能覆盖各自采集快照。 */
  @Test
  public void routedArchiveUsesTrustedTenantNamespace() throws Exception {
    FileArchiveStorage archive = files();
    Map<String, Database> databases = new LinkedHashMap<>();
    String commonId = null;
    for (String tenant : Arrays.asList("tenant-a", "tenant-b")) {
      Database db = PlatformTest.database();
      db.configureArchive(archive, tenant);
      databases.put(tenant, db);
      AtomicLong now = new AtomicLong(System.currentTimeMillis());
      ValidationService svc = new ValidationService(db, now::get);
      svc.registerScene("admin", LimitExample.plan("http://127.0.0.1:9999"));
      EvidenceEvent e = LimitExample.evidence("same-key", "PASS");
      e.evidence = Json.tree(Collections.singletonMap("tenantValue", tenant));
      Receipt r = svc.submitEvidence(e.appId, e);
      if (commonId == null) commonId = r.id;
      else assertEquals(commonId, r.id);
      CaseView cv = svc.queryCase(e.appId, r.id);
      for (TaskState t : cv.tasks.values()) {
        ValidationReport report = ValidationReport.forTask(t.task);
        for (CheckSpec c : t.task.checks)
          report.checks.add(CheckResult.of(c.checkId, CheckStatus.PASS, "TEST"));
        svc.reportValidation(t.task.principal, report);
      }
      assertEquals(
          1, cycle(new LifecycleService(db, policy(), PlatformMetrics.DISABLED), now.get() + 2000));
    }
    Database route = new Database(databases);
    ValidationService query = new ValidationService(route, System::currentTimeMillis);
    for (String tenant : databases.keySet())
      try (TenantContext ignored = TenantContext.open(tenant)) {
        CaseView cv = query.queryCase("trade-source", commonId);
        assertEquals(tenant, cv.results.get("CANDIDATE").evidence.path("tenantValue").asText());
      }
  }
  /** 归档之后物理损坏必须使详情报错，不能使用已清空字段返回成功但空结果。 */
  @Test
  public void corruptedStoredPayloadFailsClosed() throws Exception {
    Path folder = temporary.newFolder().toPath();
    PlatformTest p = setup(new FileArchiveStorage(folder, 8388608, 104857600));
    CaseView cv = p.submit("PASS");
    p.all(cv, CheckStatus.PASS);
    assertEquals(
        1,
        cycle(new LifecycleService(p.db, policy(), PlatformMetrics.DISABLED), p.now.get() + 2000));
    CaseRecord row = p.db.read(c -> p.db.mapper(CaseMapper.class).selectById(cv.caseId));
    Files.write(
        folder.resolve(row.getArchiveKey()), new byte[] {0}, StandardOpenOption.TRUNCATE_EXISTING);
    try {
      p.service.queryCase(cv.appId, cv.caseId);
      fail();
    } catch (IllegalStateException expected) {
    }
  }
}
