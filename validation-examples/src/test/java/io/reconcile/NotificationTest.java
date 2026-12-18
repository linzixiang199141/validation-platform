package io.reconcile;

import static org.junit.Assert.*;

import io.reconcile.api.http.HttpJsonClient;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.model.NotificationModels.*;
import io.reconcile.api.security.TenantContext;
import io.reconcile.api.support.Json;
import io.reconcile.server.monitoring.PlatformMetrics;
import io.reconcile.server.notification.*;
import io.reconcile.server.schedule.WorkRetryPolicy;
import io.reconcile.server.service.WorkOperationsService;
import io.reconcile.store.Database;
import io.reconcile.store.mapper.NotificationMapper;
import io.reconcile.store.mapper.WorkMapper;
import io.reconcile.store.queue.DurableQueue;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.*;

/** 通知可靠性与隔离测试；仅向随机本机端口发送测试数据。 */
public class NotificationTest {
  /** 可控平台场景与时钟。 */
  private PlatformTest p;
  /** 可控内存渠道。 */
  private Capture channel;
  /** 平台通知服务。 */
  private NotificationService service;
  /** 默认渠道注册表。 */
  private NotificationRegistry registry;
  /** 每例建立隔离H2。 */
  @Before
  public void setup() {
    p = new PlatformTest();
    p.setup();
    p.now.set(100000);
    channel = new Capture();
    registry = registry(true, "default", "first", channel);
    service = new NotificationService(p.db, registry, p.now::get);
    p.service.setNotifications(service);
  }
  /** 可记录正文并模拟失败的渠道。 */
  private static final class Capture implements NotificationChannel {
    /** 所有发送快照。 */
    final List<String> packets = new ArrayList<>();
    /** 是否模拟渠道异常。 */
    boolean fail;
    /** 类型匹配部署。 */
    public String type() {
      return "TEST";
    }
    /** 测试通道无外部地址。 */
    public void validate(NotificationProperties.Target t) {}
    /** 保存序列化快照，不修改传入正文。 */
    public void send(NotificationProperties.Target t, Packet p) throws Exception {
      packets.add(Json.write(p));
      if (fail) throw new java.io.IOException("sensitive-address-token");
    }
  }
  /** 构造固定租户目标。 */
  private static NotificationRegistry registry(
      boolean enabled, String tenant, String endpoint, NotificationChannel channel) {
    NotificationProperties props = new NotificationProperties();
    props.setEnabled(enabled);
    NotificationProperties.Target t = new NotificationProperties.Target();
    t.setTitle("测试");
    t.setEndpoint(endpoint);
    t.setType(channel.type());
    props.getChannels().put(tenant, Collections.singletonMap("team", t));
    return new NotificationRegistry(props, Collections.singletonList(channel));
  }
  /** 创建测试订阅。 */
  private Subscription subscribe() {
    Subscription s = new Subscription();
    s.subscriptionId = "limit-alert";
    s.appId = "trade-source";
    s.sceneId = "LIMIT_CHECK";
    s.title = "限额限次异常";
    s.channelRef = "team";
    s.eventTypes = String.join(",", NotificationRegistry.EVENTS);
    s.windowMs = 1000;
    s.enabled = true;
    return service.save("admin", s);
  }
  /** 构造同场景最小事件快照，用于精确验证存储事务。 */
  private CaseView cv(String id) {
    CaseView c = new CaseView();
    c.caseId = id;
    c.appId = "trade-source";
    c.sceneId = "LIMIT_CHECK";
    c.status = "DIFF";
    c.eventSeq = 1;
    return c;
  }
  /** 注册单次差异，必须在平台事务中。 */
  private void record(String id) {
    p.db.tx(
        c -> {
          service.record(c, cv(id), "DIFF", "NONE", "outcome:1", p.now.get());
          return null;
        });
  }
  /** 查询完整测试窗口。 */
  private Query query() {
    Query q = new Query();
    q.appId = "trade-source";
    q.sceneId = "LIMIT_CHECK";
    q.fromAt = 0;
    q.toAt = 10000000;
    return q;
  }
  /** 获取投递摘要。 */
  private List<Delivery> deliveries() {
    return service.list("trade-source", query()).rows;
  }
  /** 读取有界事件详情。 */
  private Detail detail(String id) {
    DetailQuery q = new DetailQuery();
    q.deliveryId = id;
    return service.detail("trade-source", q);
  }
  /** 新建独立发送器，测试直接tick不启动调度线程。 */
  private NotificationWorker worker(NotificationRegistry r) {
    return new NotificationWorker(
        "default",
        p.db,
        r,
        new WorkRetryPolicy(2, 100, 1000),
        p.now::get,
        PlatformMetrics.DISABLED);
  }
  /** 回滚不得留下事件、批次或待发送工作。 */
  @Test
  public void rollbackIsAtomic() {
    subscribe();
    try {
      p.db.tx(
          c -> {
            service.record(c, cv("c"), "DIFF", "NONE", "outcome:1", p.now.get());
            throw new IllegalStateException("rollback");
          });
      fail();
    } catch (IllegalStateException expected) {
    }
    assertTrue(deliveries().isEmpty());
    assertEquals(0, new DurableQueue(p.db).count("PENDING"));
  }
  /** 无事务调用被拒绝，避免错误装配造成部分提交。 */
  @Test
  public void requiresExistingTransaction() {
    try {
      service.record(null, cv("c"), "DIFF", "NONE", "outcome:1", 1);
      fail();
    } catch (IllegalStateException expected) {
      assertTrue(expected.getMessage().contains("transaction"));
    }
  }
  /** 重复源事件幂等，不同实例在窗口内合并。 */
  @Test
  public void deduplicatesAndGroups() {
    subscribe();
    record("a");
    record("a");
    record("b");
    assertEquals(1, deliveries().size());
    assertEquals(2, deliveries().get(0).eventCount);
    assertEquals(2, detail(deliveries().get(0).deliveryId).events.size());
    assertEquals(1, new DurableQueue(p.db).count("PENDING"));
  }
  /** 多线程竞争同一合并键不会丢计数。 */
  @Test
  public void concurrentGrouping() throws Exception {
    subscribe();
    ExecutorService pool = Executors.newFixedThreadPool(4);
    try {
      List<Future<?>> fs = new ArrayList<>();
      for (int i = 0; i < 12; i++) {
        final String id = "case" + i;
        fs.add(pool.submit(() -> record(id)));
      }
      for (Future<?> f : fs) f.get(20, TimeUnit.SECONDS);
    } finally {
      pool.shutdownNow();
    }
    assertEquals(1, deliveries().size());
    assertEquals(12, deliveries().get(0).eventCount);
  }
  /** 封存后的重试正文与ID相同，晚到旧窗口另建批次。 */
  @Test
  public void immutableRetryAndSealedOverflow() {
    subscribe();
    record("a");
    String original = deliveries().get(0).deliveryId;
    channel.fail = true;
    p.now.set(101000);
    try (NotificationWorker w = worker(registry)) {
      w.tick();
      assertTrue(detail(original).delivery.sealed);
      assertEquals("PENDING", detail(original).delivery.state);
      p.now.set(100500);
      record("b");
      assertEquals(2, deliveries().size());
      assertEquals(1, detail(original).delivery.eventCount);
      p.now.set(101100);
      channel.fail = false;
      w.tick();
      w.tick();
    }
    assertEquals("DONE", detail(original).delivery.state);
    assertEquals(channel.packets.get(0), channel.packets.get(channel.packets.size() - 1));
  }
  /** 重试耗尽成为可审计补投的任务，错误不泄露凭据。 */
  @Test
  public void finiteRetryAndAuditedReplay() {
    subscribe();
    record("a");
    String id = deliveries().get(0).deliveryId;
    channel.fail = true;
    p.now.set(101000);
    try (NotificationWorker w = worker(registry)) {
      w.tick();
      p.now.addAndGet(100);
      w.tick();
      assertEquals("DEAD", detail(id).delivery.state);
      assertEquals("CHANNEL_DELIVERY_FAILED", detail(id).delivery.lastError);
      WorkOperationsService ops = new WorkOperationsService(p.db, p.now::get);
      io.reconcile.api.model.WorkOperationsModels.Detail d = ops.detail("admin", "notify:" + id);
      assertTrue(d.work.retryable);
      io.reconcile.api.model.WorkOperationsModels.Retry r =
          new io.reconcile.api.model.WorkOperationsModels.Retry();
      r.workId = d.work.workId;
      r.expectedRevision = d.work.revision;
      r.requestId = "notification-replay-command";
      r.reason = "渠道恢复";
      ops.retry("admin", r);
      channel.fail = false;
      w.tick();
      assertEquals("DONE", detail(id).delivery.state);
      assertEquals(1, ops.detail("admin", r.workId).history.size());
    }
  }
  /** 渠道目标变更不得将旧批次发送给新目标。 */
  @Test
  public void changedTargetIsBlocked() {
    subscribe();
    record("a");
    p.now.set(101000);
    NotificationRegistry changed = registry(true, "default", "second", channel);
    try (NotificationWorker w = worker(changed)) {
      w.tick();
    }
    assertTrue(channel.packets.isEmpty());
    assertEquals("PENDING", deliveries().get(0).state);
  }
  /** 关闭订阅停止新增，旧任务仍会发；全局关闭不领取。 */
  @Test
  public void pauseAndGlobalDisable() {
    Subscription s = subscribe();
    record("a");
    s.enabled = false;
    service.save("admin", s);
    record("b");
    assertEquals(1, deliveries().get(0).eventCount);
    p.now.set(101000);
    try (NotificationWorker w = worker(registry(false, "default", "first", channel))) {
      w.tick();
    }
    assertEquals(0, deliveries().get(0).attempts);
    try (NotificationWorker w = worker(registry)) {
      w.tick();
    }
    assertEquals("DONE", deliveries().get(0).state);
  }
  /** 网络超时重试保存幂等，过时修改拒绝覆盖新内容。 */
  @Test
  public void subscriptionRevisionAndPermissions() {
    Subscription s = subscribe();
    Subscription retry = Json.copy(s, Subscription.class);
    retry.revision = 0;
    assertEquals(1, service.save("admin", retry).revision);
    retry.title = "冲突编辑";
    p.rejects(409, () -> service.save("admin", retry));
    p.rejects(403, () -> service.save("trade-source", s));
    p.rejects(403, () -> service.list("other", query()));
    record("a");
    DetailQuery q = new DetailQuery();
    q.deliveryId = deliveries().get(0).deliveryId;
    p.rejects(403, () -> service.detail("other", q));
  }
  /** 集成真实比对状态与人工处理：重复报告/同结论处理不会重复通知。 */
  @Test
  public void resultAndHandlingHooks() {
    subscribe();
    p.plan();
    CaseView c = p.submit("PASS");
    p.all(c, CheckStatus.FAIL);
    assertEquals(1, deliveries().size());
    assertEquals("DIFF", deliveries().get(0).eventType);
    p.all(c, CheckStatus.FAIL);
    assertEquals(1, deliveries().get(0).eventCount);
    Handling h = new Handling();
    h.caseId = c.caseId;
    h.resolution = "EXPECTED";
    h.note = "已核实为预期";
    p.service.handleFinding(c.appId, h);
    p.service.handleFinding(c.appId, h);
    assertEquals(2, deliveries().size());
    assertTrue(
        deliveries().stream().anyMatch(d -> "HANDLED".equals(d.eventType) && d.eventCount == 1));
    assertEquals("DIFF", p.service.queryCase(c.appId, c.caseId).status);
  }
  /** 超时报错后迟到通过产生一次同实例恢复事件。 */
  @Test
  public void lateReportRecovery() {
    subscribe();
    p.plan();
    CaseView c = p.submit("PASS");
    p.now.addAndGet(6000);
    for (TaskState t : c.tasks.values()) p.service.expireTask(t.task.taskId, p.now.get());
    p.all(c, CheckStatus.PASS);
    assertEquals("PASS", p.service.queryCase(c.appId, c.caseId).status);
    assertEquals(1, deliveries().stream().filter(d -> "RECOVERED".equals(d.eventType)).count());
  }
  /** 传输确认后本地未登记模拟崩溃，租约到期再次发送完全相同摘要。 */
  @Test
  public void crashAfterSendUsesSamePacket() throws Exception {
    subscribe();
    record("a");
    p.now.set(101000);
    DurableQueue q = new DurableQueue(p.db);
    DurableQueue.Item stale = q.claim(NotificationService.QUEUE, p.now.get(), 1, 1000).get(0);
    Delivery d =
        p.db.tx(
            c -> {
              NotificationMapper m = p.db.mapper(NotificationMapper.class);
              Delivery x = m.lockDelivery(stale.taskId);
              m.seal(x.deliveryId);
              return x;
            });
    Packet packet = new Packet();
    packet.deliveryId = d.deliveryId;
    packet.tenantId = "default";
    packet.appId = d.appId;
    packet.sceneId = d.sceneId;
    packet.eventType = d.eventType;
    packet.resolution = d.resolution;
    packet.eventCount = d.eventCount;
    packet.firstAt = d.firstAt;
    packet.lastAt = d.lastAt;
    packet.samples =
        p.db.read(c -> p.db.mapper(NotificationMapper.class).events(d.deliveryId, null, 10));
    registry.send(d, packet);
    p.now.addAndGet(1000);
    try (NotificationWorker w = worker(registry)) {
      w.tick();
    }
    assertEquals(2, channel.packets.size());
    assertEquals(channel.packets.get(0), channel.packets.get(1));
    assertEquals(
        0,
        (int)
            p.db.tx(
                c ->
                    p.db
                        .mapper(WorkMapper.class)
                        .retry(stale.id, stale.token, 999999, "stale", "DEAD")));
    assertEquals("DONE", detail(d.deliveryId).delivery.state);
  }
  /** 两个可信租户同名场景使用独立库、渠道和查询。 */
  @Test
  public void tenantIsolation() {
    Database a = PlatformTest.database(), b = PlatformTest.database();
    Map<String, Database> map = new LinkedHashMap<>();
    map.put("alpha", a);
    map.put("beta", b);
    NotificationService routed =
        new NotificationService(
            new Database(map), registry(true, "alpha", "first", channel), p.now::get);
    Subscription s = subscribe();
    s.revision = 0;
    try (TenantContext ignored = TenantContext.open("alpha")) {
      routed.save("admin", s);
      a.tx(
          c -> {
            routed.record(c, cv("c"), "DIFF", "NONE", "outcome:1", p.now.get());
            return null;
          });
      assertEquals(1, routed.list("admin", query()).rows.size());
    }
    try (TenantContext ignored = TenantContext.open("beta")) {
      assertTrue(routed.catalog("admin").channels.isEmpty());
      assertTrue(routed.list("admin", query()).rows.isEmpty());
    }
  }
  /** Webhook实际只向本机随机接收器发送，验证幂等键、认证与2xx语义。 */
  @Test
  public void loopbackWebhook() throws Exception {
    com.sun.net.httpserver.HttpServer server =
        com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
    AtomicReference<String> key = new AtomicReference<>(),
        auth = new AtomicReference<>(),
        body = new AtomicReference<>();
    AtomicInteger response = new AtomicInteger(204);
    server.createContext(
        "/notify",
        exchange -> {
          key.set(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
          auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
          java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
          byte[] buf = new byte[1024];
          int n;
          while ((n = exchange.getRequestBody().read(buf)) != -1) out.write(buf, 0, n);
          body.set(new String(out.toByteArray(), java.nio.charset.StandardCharsets.UTF_8));
          exchange.getResponseHeaders().set("Location", "http://127.0.0.1:1/never");
          exchange.sendResponseHeaders(response.get(), -1);
          exchange.close();
        });
    server.start();
    try {
      NotificationProperties.Target t = new NotificationProperties.Target();
      t.setEndpoint("http://127.0.0.1:" + server.getAddress().getPort() + "/notify");
      t.setToken("local-test-secret");
      WebhookNotificationChannel ch = new WebhookNotificationChannel();
      ch.validate(t);
      Packet packet = new Packet();
      packet.deliveryId = "delivery-1";
      ch.send(t, packet);
      assertEquals("delivery-1", key.get());
      assertEquals("Bearer local-test-secret", auth.get());
      assertTrue(body.get().contains("delivery-1"));
      response.set(302);
      try {
        ch.send(t, packet);
        fail();
      } catch (java.io.IOException expected) {
        assertEquals(
            "CHANNEL_HTTP_REJECTED_302", ((NotificationDeliveryException) expected).safeCode());
      }
      t.setEndpoint("http://example.invalid/notify");
      try {
        ch.validate(t);
        fail();
      } catch (IllegalArgumentException expected) {
      }
    } finally {
      server.stop(0);
    }
  }
  /** 真实MVC装配注册接口，默认关闭且无需外部通知。 */
  @Test
  public void springMvcRoutesAreImported() throws Exception {
    try (org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext context =
        (org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext)
            new org.springframework.boot.builder.SpringApplicationBuilder(
                    io.reconcile.server.ServerApplication.class)
                .run(
                    "--spring.config.location=classpath:/application-example.yml",
                    "--server.port=0",
                    "--server.address=127.0.0.1",
                    "--validation.server.initialize-schema=true",
                    "--validation.server.schema=/schema.sql",
                    "--validation.server.db-user=sa",
                    "--validation.server.db-password=",
                    "--validation.server.jdbc-url=jdbc:h2:mem:notify-http-"
                        + UUID.randomUUID()
                        + ";DB_CLOSE_DELAY=-1",
                    "--validation.server.tokens.admin=notify-admin-test")) {
      HttpJsonClient http =
          new HttpJsonClient(
              "http://127.0.0.1:" + context.getWebServer().getPort(), "notify-admin-test", 5000);
      assertFalse(
          http.post("/notifications/catalog", Collections.emptyMap(), Catalog.class).enabled);
      assertTrue(http.post("/notifications/list", query(), Page.class).rows.isEmpty());
    }
  }

  /** 通知持久化失败时，报告、结果与原任务报告共同回滚。 */
  @Test
  public void resultHookRollback() {
    subscribe();
    p.plan();
    CaseView c = p.submit("PASS");
    java.util.Iterator<TaskState> states = c.tasks.values().iterator();
    TaskState first = states.next(), last = states.next();
    p.service.reportValidation(first.task.principal, p.report(first.task, CheckStatus.PASS));
    p.db.tx(
        conn -> {
          try (java.sql.Statement sql = conn.createStatement()) {
            sql.execute("DROP TABLE notification_event");
          }
          return null;
        });
    try {
      p.service.reportValidation(last.task.principal, p.report(last.task, CheckStatus.FAIL));
      fail();
    } catch (RuntimeException expected) {
    }
    CaseView after = p.service.queryCase(c.appId, c.caseId);
    assertEquals("WAIT", after.status);
    assertNull(after.tasks.get(last.task.taskId).report);
    assertNull(p.service.queryFinding(c.appId, c.caseId));
    assertTrue(deliveries().isEmpty());
  }
  /** 同一创建时间的51个批次靠二元游标不漏不重。 */
  @Test
  public void cursorPagination() {
    Subscription s = subscribe();
    for (int i = 0; i < 51; i++) {
      if (i > 0) {
        s.title = "订阅" + i;
        s = service.save("admin", s);
      }
      record("case" + i);
    }
    Query q = query();
    Page first = service.list("admin", q);
    assertEquals(50, first.rows.size());
    assertNotNull(first.beforeId);
    q.beforeAt = first.beforeAt;
    q.beforeId = first.beforeId;
    Page second = service.list("admin", q);
    assertEquals(1, second.rows.size());
    assertFalse(
        first.rows.stream().anyMatch(d -> d.deliveryId.equals(second.rows.get(0).deliveryId)));
    assertNull(second.beforeId);
  }
  /** 51个事件详情分两页，不把全部证据装入内存。 */
  @Test
  public void eventPagination() {
    subscribe();
    for (int i = 0; i < 51; i++) record("case" + i);
    String id = deliveries().get(0).deliveryId;
    Detail first = detail(id);
    assertEquals(50, first.events.size());
    DetailQuery q = new DetailQuery();
    q.deliveryId = id;
    q.afterEventId = first.afterEventId;
    Detail second = service.detail("admin", q);
    assertEquals(1, second.events.size());
    assertNull(second.afterEventId);
  }

  /** 多租户启用通知的真实Spring装配，验证手工创建的租户规则服务也登记通知。 */
  @Test
  public void springTenantWorkersKeepNotificationHooks() throws Exception {
    try (org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext context =
        (org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext)
            new org.springframework.boot.builder.SpringApplicationBuilder(
                    io.reconcile.server.ServerApplication.class)
                .run(
                    "--spring.config.location=classpath:/application-example.yml",
                    "--server.port=0",
                    "--server.address=127.0.0.1",
                    "--validation.server.tenancy.enabled=true",
                    "--validation.server.tenancy.tenants.alpha.jdbc-url=jdbc:h2:mem:notify-tenant-"
                        + UUID.randomUUID()
                        + ";DB_CLOSE_DELAY=-1",
                    "--validation.server.tenancy.tenants.alpha.db-user=sa",
                    "--validation.server.tenancy.tenants.alpha.db-password=",
                    "--validation.server.tenancy.tenants.alpha.initialize-schema=true",
                    "--validation.server.tenancy.tenants.alpha.schema=/schema.sql",
                    "--validation.server.tenancy.tenants.alpha.principals.admin=admin",
                    "--validation.server.tenancy.tenants.alpha.principals.trade-source=trade-source",
                    "--validation.server.notifications.enabled=true",
                    "--validation.server.notifications.poll-ms=60000",
                    "--validation.server.notifications.channels.alpha.team.title=local-test",
                    "--validation.server.notifications.channels.alpha.team.endpoint=http://127.0.0.1:1/not-sent")) {
      io.reconcile.server.tenant.TenantResources resources =
          context.getBean(io.reconcile.server.tenant.TenantResources.class);
      NotificationService ns = context.getBean(NotificationService.class);
      try (TenantContext ignored = TenantContext.open("alpha")) {
        Subscription sub = new Subscription();
        sub.subscriptionId = "tenant-notify";
        sub.appId = "trade-source";
        sub.sceneId = "LIMIT_CHECK";
        sub.title = "tenant";
        sub.channelRef = "team";
        sub.windowMs = 3600000;
        sub.enabled = true;
        sub.eventTypes = "MISSING";
        ns.save("admin", sub);
        io.reconcile.server.service.ValidationService fixed = resources.service("alpha");
        fixed.registerScene(
            "admin", io.reconcile.remotecompat.LimitExample.plan("http://127.0.0.1:1/not-called"));
        Receipt r =
            fixed.openCase(
                "trade-source", io.reconcile.remotecompat.LimitExample.evidence("missing", "PASS"));
        fixed.expireCase(r.id, System.currentTimeMillis() + 60000);
        Query q = query();
        q.fromAt = System.currentTimeMillis() - 60000;
        q.toAt = System.currentTimeMillis() + 60000;
        assertEquals(1, ns.list("admin", q).rows.size());
        assertEquals("MISSING", ns.list("admin", q).rows.get(0).eventType);
      }
    }
  }
}
