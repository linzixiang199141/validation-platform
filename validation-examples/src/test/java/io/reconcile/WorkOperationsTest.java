package io.reconcile;

import static org.junit.Assert.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import io.reconcile.api.model.Models.*;
import io.reconcile.api.model.WorkOperationsModels.*;
import io.reconcile.api.security.TenantContext;
import io.reconcile.api.support.Json;
import io.reconcile.server.controller.WorkOperationsController;
import io.reconcile.server.schedule.*;
import io.reconcile.server.service.*;
import io.reconcile.store.Database;
import io.reconcile.store.mapper.*;
import io.reconcile.store.queue.DurableQueue;
import io.reconcile.web.exception.ValidationExceptionHandler;
import io.reconcile.web.security.BearerAuthenticationFilter;
import java.util.*;
import java.util.concurrent.*;
import org.junit.*;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 真实H2/MyBatis事务验证运维入口、幂等补投、并发租约和租户边界；不连接本地MySQL。 */
public class WorkOperationsTest {
  /** 隔离平台测试装置。 */
  private PlatformTest p;
  /** 被测管理员服务。 */
  private WorkOperationsService ops;
  /** 原任务队列。 */
  private DurableQueue queue;
  /** 每个测试新建独立数据库。 */
  @Before
  public void setup() {
    p = new PlatformTest();
    p.setup();
    ops = new WorkOperationsService(p.db, p.now::get);
    queue = new DurableQueue(p.db);
  }
  /** 登记一项失败到期工作，租约按原队列释放。 */
  private String dead(String name) {
    String id = "case-deadline:" + name;
    p.db.tx(
        c -> {
          queue.enqueueReference(c, "DEADLINE", id, name, null, p.now.get());
          return null;
        });
    DurableQueue.Item i = queue.claim("DEADLINE", p.now.get(), 1, 1000).get(0);
    queue.retry(i, p.now.get(), "DatabaseUnavailable", true);
    return id;
  }
  /** 生成只针对当前快照的一条管理命令。 */
  private Retry command(String id) {
    Retry q = new Retry();
    q.workId = id;
    q.requestId = UUID.randomUUID().toString();
    q.expectedRevision = ops.detail("admin", id).work.revision;
    q.reason = "已修复数据库连接，恢复原到期检查";
    return q;
  }
  /** 有界查询装置。 */
  private Query query() {
    Query q = new Query();
    q.queue = "DEADLINE";
    q.fromAt = p.now.get() - 1000;
    q.toAt = p.now.get() + 1000;
    return q;
  }
  /** 相同时间的游标不重不漏，接口不暴露消息或租约凭据。 */
  @Test
  public void queryAuthorizationAndCursor() {
    for (int i = 0; i < 4; i++) dead("c" + i);
    Query q = query();
    q.limit = 2;
    Page a = ops.list("admin", q);
    assertEquals(2, a.rows.size());
    q.afterAt = a.afterAt;
    q.afterId = a.afterId;
    Page b = ops.list("admin", q);
    assertEquals(2, b.rows.size());
    assertNull(b.afterId);
    Set<String> ids = new HashSet<>();
    a.rows.forEach(w -> ids.add(w.workId));
    b.rows.forEach(w -> ids.add(w.workId));
    assertEquals(4, ids.size());
    p.rejects(403, () -> ops.list("trade-source", q));
    q.toAt = q.fromAt + 32L * 86400000;
    p.rejects(422, () -> ops.list("admin", q));
    String json = Json.write(a);
    assertFalse(json.contains("payload"));
    assertFalse(json.contains("leaseToken"));
  }
  /** 同一命令幂等，不同命令与陈旧快照冲突，审计保留原次数。 */
  @Test
  public void retryIsAuditedAndIdempotent() {
    String id = dead("case");
    Retry q = command(id);
    Audit a = ops.retry("admin", q);
    assertEquals(1, a.beforeAttempts);
    assertEquals(q.requestId, ops.retry("admin", q).requestId);
    Detail d = ops.detail("admin", id);
    assertEquals("PENDING", d.work.state);
    assertEquals(0, d.work.attempts);
    assertEquals(1, d.history.size());
    q.reason = "changed";
    p.rejects(409, () -> ops.retry("admin", q));
    q.requestId = UUID.randomUUID().toString();
    p.rejects(409, () -> ops.retry("admin", q));
    p.rejects(403, () -> ops.detail("platform", id));
  }
  /** 重复并发点击只登记一次；不同工作争用同命令ID不能同时恢复。 */
  @Test
  public void concurrentCommandsDoNotDoubleReplay() throws Exception {
    String a = dead("a"), b = dead("b");
    Retry command = command(a);
    ExecutorService pool = Executors.newFixedThreadPool(4);
    try {
      List<Future<Audit>> fs = new ArrayList<>();
      for (int i = 0; i < 8; i++) fs.add(pool.submit(() -> ops.retry("admin", command)));
      for (Future<Audit> f : fs)
        assertEquals(command.requestId, f.get(10, TimeUnit.SECONDS).requestId);
      assertEquals(1, ops.detail("admin", a).history.size());
      Retry conflict = command(b);
      conflict.requestId = command.requestId;
      p.rejects(409, () -> ops.retry("admin", conflict));
      assertEquals("DEAD", ops.detail("admin", b).work.state);
    } finally {
      pool.shutdownNow();
    }
  }
  /** 审计失败时恢复状态也必须回滚。 */
  @Test
  public void auditFailureRollsBackReplay() {
    String id = dead("rollback");
    Retry q = command(id);
    p.db.tx(
        c -> {
          c.createStatement()
              .execute(
                  "ALTER TABLE work_operation ADD CONSTRAINT reject_audit CHECK(before_attempts < 0)");
          return null;
        });
    try {
      ops.retry("admin", q);
      fail();
    } catch (RuntimeException expected) {
    }
    assertEquals("DEAD", ops.detail("admin", id).work.state);
    assertEquals(1, ops.detail("admin", id).work.attempts);
    assertTrue(ops.detail("admin", id).history.isEmpty());
  }
  /** 已完成、等待或持有租约的工作不能人工抢占。 */
  @Test
  public void rejectsPendingDoneAndActiveLease() {
    String id = dead("states");
    Retry q = command(id);
    p.db.tx(
        c -> {
          c.createStatement()
              .executeUpdate("UPDATE durable_work SET lease_until=" + (p.now.get() + 1000));
          return null;
        });
    assertFalse(ops.detail("admin", id).work.retryable);
    p.rejects(409, () -> ops.retry("admin", q));
    p.db.tx(
        c -> {
          c.createStatement().executeUpdate("UPDATE durable_work SET lease_until=0,state='DONE'");
          return null;
        });
    assertFalse(ops.detail("admin", id).work.retryable);
    p.rejects(409, () -> ops.retry("admin", command(id)));
  }
  /** 重试延后后，过期候选不能绕过available_at提前领取；旧token不能改写终态。 */
  @Test
  public void staleWorkersCannotReopenOrIgnoreBackoff() {
    String id = dead("fence");
    ops.retry("admin", command(id));
    DurableQueue.Item old = queue.claim("DEADLINE", p.now.get(), 1, 100).get(0);
    queue.retry(old, p.now.get() + 5000, "Temporary", false);
    int claimed =
        p.db.tx(
            c -> p.db.mapper(WorkMapper.class).claim(id, p.now.get(), p.now.get() + 100, "stale"));
    assertEquals(0, claimed);
    DurableQueue.Item fresh = queue.claim("DEADLINE", p.now.get() + 5000, 1, 100).get(0);
    queue.complete(fresh);
    queue.retry(old, p.now.get(), "LateFailure", true);
    queue.retry(fresh, p.now.get(), "LateFailure", false);
    assertEquals("DONE", ops.detail("admin", id).work.state);
  }
  /** 规则执行超时或已有报告时必须创建重验实例，不能修改原任务期限。 */
  @Test
  public void completedOrExpiredDispatchCannotReplay() {
    p.plan();
    CaseView cv = p.submit("PASS");
    TaskState ts = cv.tasks.values().iterator().next();
    String id = "dispatch:" + ts.task.taskId;
    for (DurableQueue.Item i : queue.claim("DISPATCH", p.now.get(), 100, 1000))
      queue.retry(i, p.now.get(), "ExecutorUnavailable", true);
    assertTrue(ops.detail("admin", id).work.retryable);
    p.now.set(ts.task.deadlineAt);
    assertFalse(ops.detail("admin", id).work.retryable);
    p.now.set(ts.task.deadlineAt - 1);
    p.all(cv, CheckStatus.PASS);
    assertFalse(ops.detail("admin", id).work.retryable);
  }
  /** 原MQ消息包含截止时间，补投保持整个载荷完全不变。 */
  @Test
  public void rocketMqReplayPreservesIdentityAndDeadline() {
    ScheduledWork e = new ScheduledWork();
    e.caseId = "mq";
    e.eventId = "case-deadline:mq";
    e.kind = ScheduledWork.Kind.CASE_DEADLINE;
    e.executeAt = p.now.get() + 9999;
    String body = Json.write(e);
    p.db.tx(
        c -> {
          queue.enqueue(c, "ROCKETMQ_OUTBOUND", e.eventId, body, p.now.get());
          return null;
        });
    DurableQueue.Item i = queue.claim("ROCKETMQ_OUTBOUND", p.now.get(), 1, 100).get(0);
    queue.retry(i, p.now.get(), "BrokerUnavailable", true);
    Detail d = ops.detail("admin", e.eventId);
    assertTrue(d.work.retryable);
    assertEquals("mq", d.work.caseId);
    ops.retry("admin", command(e.eventId));
    assertEquals(body, p.db.read(c -> p.db.mapper(WorkMapper.class).body(e.eventId)));
  }
  /** MQ发送失败达到统一预算后停止自动重发。 */
  @Test
  public void outboundRetriesAreBounded() {
    ValidationService service = new ValidationService(p.db, p.now::get, SchedulingMode.ROCKETMQ);
    ScheduledWork e = new ScheduledWork();
    e.caseId = "outbound";
    e.eventId = "case-deadline:outbound";
    e.kind = ScheduledWork.Kind.CASE_DEADLINE;
    e.executeAt = p.now.get();
    p.db.tx(
        c -> {
          queue.enqueue(c, "ROCKETMQ_OUTBOUND", e.eventId, Json.write(e), p.now.get());
          return null;
        });
    try (PlatformWorker worker =
        new PlatformWorker(
                p.db,
                service,
                new io.reconcile.engine.operator.RuleOperatorRegistry(),
                w -> {
                  throw new IllegalStateException("Broker down");
                })
            .retryPolicy(new WorkRetryPolicy(2, 100, 1000))) {
      worker.publishScheduled(p.now.get());
      assertEquals("PENDING", ops.detail("admin", e.eventId).work.state);
      worker.publishScheduled(System.currentTimeMillis() + 2000);
      assertEquals("DEAD", ops.detail("admin", e.eventId).work.state);
      assertEquals(2, ops.detail("admin", e.eventId).work.attempts);
    }
  }
  /** 到期处理失败同样耗尽，无限重试不再吞没运维故障。 */
  @Test
  public void deadlineRetriesAreBounded() {
    p.plan();
    CaseView cv = p.submit("PASS");
    p.db.tx(
        c -> {
          c.createStatement().execute("DROP TABLE validation_case");
          return null;
        });
    try (PlatformWorker worker =
        new PlatformWorker(p.db, p.service).retryPolicy(new WorkRetryPolicy(1, 100, 1000))) {
      worker.expireDue(p.now.get() + 10000000);
      Query q = query();
      q.toAt = p.now.get() + 20000000;
      assertFalse(ops.list("admin", q).rows.isEmpty());
      assertTrue(ops.list("admin", q).rows.stream().allMatch(w -> "DEAD".equals(w.state)));
    }
  }
  /** 同名工作键在两个租户库独立，未知租户没有默认回退。 */
  @Test
  public void tenantScopeCoversReplayAndAudit() {
    String id = dead("tenant");
    Database other = PlatformTest.database();
    Map<String, Database> map = new HashMap<>();
    map.put("alpha", p.db);
    map.put("beta", other);
    WorkOperationsService routed = new WorkOperationsService(new Database(map), p.now::get);
    try (TenantContext ignored = TenantContext.open("beta")) {
      p.rejects(404, () -> routed.detail("admin", id));
    }
    try (TenantContext ignored = TenantContext.open("alpha")) {
      routed.retry("admin", command(id));
      assertEquals(1, routed.detail("admin", id).history.size());
    }
  }
  /** HTTP鉴权和协议错误由真实过滤器及Spring MVC处理。 */
  @Test
  public void httpRoutesRequireAdministrator() throws Exception {
    String id = dead("http");
    Map<String, String> tokens = new HashMap<>();
    tokens.put("admin", "operations-admin-test-token");
    tokens.put("trade-source", "operations-app-test-token");
    MockMvc mvc =
        MockMvcBuilders.standaloneSetup(new WorkOperationsController(ops))
            .setControllerAdvice(new ValidationExceptionHandler())
            .addFilters(new BearerAuthenticationFilter(tokens))
            .build();
    String body = Json.write(query());
    assertEquals(
        401,
        mvc.perform(
                post("/operations/work/list").contentType(MediaType.APPLICATION_JSON).content(body))
            .andReturn()
            .getResponse()
            .getStatus());
    assertEquals(
        403,
        mvc.perform(
                post("/operations/work/list")
                    .header("Authorization", "Bearer operations-app-test-token")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(body))
            .andReturn()
            .getResponse()
            .getStatus());
    assertEquals(
        200,
        mvc.perform(
                post("/operations/work/retry")
                    .header("Authorization", "Bearer operations-admin-test-token")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(Json.write(command(id))))
            .andReturn()
            .getResponse()
            .getStatus());
  }
  /** 重试参数边界和最大退避保持可预测。 */
  @Test
  public void policyBounds() {
    WorkRetryPolicy p = new WorkRetryPolicy(3, 100, 250);
    assertEquals(1250, p.nextAt(1000, 10));
    assertFalse(p.exhausted(2, false));
    assertTrue(p.exhausted(3, false));
    assertTrue(p.exhausted(1, true));
    try {
      new WorkRetryPolicy(0, 100, 250);
      fail();
    } catch (IllegalArgumentException expected) {
    }
  }
}
