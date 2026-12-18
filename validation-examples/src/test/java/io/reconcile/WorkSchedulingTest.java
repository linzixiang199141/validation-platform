package io.reconcile;

import static org.junit.Assert.*;

import io.reconcile.api.model.Models.*;
import io.reconcile.api.security.TenantContext;
import io.reconcile.api.support.Json;
import io.reconcile.engine.operator.RuleOperatorRegistry;
import io.reconcile.server.schedule.*;
import io.reconcile.server.service.ValidationService;
import io.reconcile.store.Database;
import io.reconcile.store.queue.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.Test;

/** 在隔离 H2 中验证批抢、分桶、续租、背压、清理和轻量检查；不使用用户的本地数据库。 */
public class WorkSchedulingTest {
  /** 将指定数量的工作放入测试队列；模拟真实事务登记，时间由测试控制。 */
  private void enqueue(Database db, DurableQueue queue, String name, int count, long at) {
    db.tx(
        c -> {
          for (int i = 0; i < count; i++) queue.enqueue(c, name, name + "-" + i, "{}", at);
          return null;
        });
  }
  /** 不同桶范围覆盖全部任务且互不相交；条件租约防止同一批被重复持有。 */
  @Test
  public void bucketsAreDisjointAndCoverAllWork() {
    Database db = PlatformTest.database();
    DurableQueue queue = new DurableQueue(db);
    enqueue(db, queue, "B", 500, 1);
    List<DurableQueue.Item> left =
        queue.claim(
            "B", 1, 1000, 100, new QueueClaimOptions(0, 127, QueueClaimOptions.Mode.OPTIMISTIC));
    List<DurableQueue.Item> right =
        queue.claim(
            "B", 1, 1000, 100, new QueueClaimOptions(128, 255, QueueClaimOptions.Mode.OPTIMISTIC));
    assertFalse(left.isEmpty());
    assertFalse(right.isEmpty());
    Set<String> ids = new HashSet<>();
    for (DurableQueue.Item i : left) {
      assertTrue(QueueClaimOptions.bucket(i.id) <= 127);
      assertTrue(ids.add(i.id));
    }
    for (DurableQueue.Item i : right) {
      assertTrue(QueueClaimOptions.bucket(i.id) >= 128);
      assertTrue(ids.add(i.id));
    }
    assertEquals(500, ids.size());
    assertTrue(queue.claim("B", 1, 1000, 100).isEmpty());
  }
  /** 多实例争同一批时，只能有一个有效持有者；持续多轮领取最终不遗漏。 */
  @Test
  public void concurrentBatchesDoNotDuplicateOwners() throws Exception {
    Database db = PlatformTest.database();
    DurableQueue queue = new DurableQueue(db);
    enqueue(db, queue, "C", 120, 1);
    ExecutorService pool = Executors.newFixedThreadPool(4);
    Set<String> ids = ConcurrentHashMap.newKeySet();
    try {
      List<Future<?>> fs = new ArrayList<>();
      for (int n = 0; n < 4; n++)
        fs.add(
            pool.submit(
                () -> {
                  for (int loop = 0; loop < 40; loop++)
                    for (DurableQueue.Item item : queue.claim("C", 1, 12, 10000))
                      assertTrue("Duplicate current lease", ids.add(item.id));
                }));
      for (Future<?> f : fs) f.get(20, TimeUnit.SECONDS);
      assertEquals(120, ids.size());
    } finally {
      pool.shutdownNow();
    }
  }
  /** 续租同步修改索引时间；旧 token 无法续租或确认后继持有者的工作。 */
  @Test
  public void renewAndTokenFencing() {
    Database db = PlatformTest.database();
    DurableQueue queue = new DurableQueue(db);
    enqueue(db, queue, "R", 1, 1);
    DurableQueue.Item old = queue.claim("R", 1, 1, 100).get(0);
    queue.renew(Arrays.asList(old), 90, 100);
    assertTrue(queue.claim("R", 101, 1, 100).isEmpty());
    DurableQueue.Item next = queue.claim("R", 190, 1, 100).get(0);
    queue.renew(Arrays.asList(old), 200, 1000);
    queue.complete(old);
    assertEquals(1, queue.count("PENDING"));
    assertEquals(1, queue.claim("R", 290, 1, 100).size());
    queue.complete(next);
    assertEquals(0, queue.count("DONE"));
  }
  /** 清理只删除有已知完成时间的过期 DONE，不删除未来、未知、故障、处理中记录。 */
  @Test
  public void cleanupIsBoundedAndExplicit() {
    Database db = PlatformTest.database();
    DurableQueue queue = new DurableQueue(db);
    enqueue(db, queue, "D", 5, 1);
    List<DurableQueue.Item> items = queue.claim("D", 1, 5, 100);
    for (int n = 0; n < 3; n++) queue.complete(items.get(n));
    queue.retry(items.get(3), 1, "failed", true);
    db.tx(
        c -> {
          c.createStatement()
              .executeUpdate("UPDATE durable_work SET completed_at=10 WHERE state='DONE'");
          c.createStatement()
              .executeUpdate(
                  "UPDATE durable_work SET completed_at=0 WHERE work_id='" + items.get(0).id + "'");
          return null;
        });
    WorkSchedulingOptions options = new WorkSchedulingOptions();
    try (PlatformWorker worker =
        new PlatformWorker(db, new ValidationService(db, System::currentTimeMillis))
            .scheduling(options)) {
      worker.cleanupDone(System.currentTimeMillis());
      assertEquals(3, queue.count("DONE"));
    }
    assertEquals(1, queue.purgeDone("D", 11, 1, QueueClaimOptions.DEFAULT));
    assertEquals(1, queue.purgeDone("D", 11, 10, QueueClaimOptions.DEFAULT));
    assertEquals(1, queue.count("DONE"));
    assertEquals(1, queue.count("DEAD"));
    assertEquals(1, queue.count("PENDING"));
  }
  /** 显式不兼容模式与非法容量在启动前拒绝，不能悄悄退回另一种执行语义。 */
  @Test
  public void invalidDeploymentFailsFast() {
    DurableQueue queue = new DurableQueue(PlatformTest.database());
    queue.validate(QueueClaimOptions.DEFAULT);
    try {
      queue.validate(new QueueClaimOptions(0, 255, QueueClaimOptions.Mode.SKIP_LOCKED));
      fail();
    } catch (IllegalArgumentException expected) {
      assertTrue(expected.getMessage().contains("MySQL"));
    }
    WorkSchedulingOptions options = new WorkSchedulingOptions();
    options.setBatchSize(1);
    try {
      options.snapshot();
      fail();
    } catch (IllegalArgumentException expected) {
    }
  }
  /** 两个执行线程可同时工作，一批仅领取四条；续租覆盖等待中的任务，不预取其余记录。 */
  @Test
  public void laneIsBoundedParallelAndRenewable() throws Exception {
    Database db = PlatformTest.database();
    DurableQueue queue = new DurableQueue(db);
    enqueue(db, queue, "L", 20, 1);
    CountDownLatch entered = new CountDownLatch(2), release = new CountDownLatch(1);
    AtomicInteger active = new AtomicInteger(), peak = new AtomicInteger();
    ExecutorService caller = Executors.newSingleThreadExecutor();
    try (BoundedWorkLane lane = new BoundedWorkLane(queue, 2, 4, 100, QueueClaimOptions.DEFAULT)) {
      Future<Integer> run =
          caller.submit(
              () ->
                  lane.runOnce(
                      "L",
                      1,
                      item -> {
                        int a = active.incrementAndGet();
                        peak.accumulateAndGet(a, Math::max);
                        entered.countDown();
                        try {
                          if (!release.await(5, TimeUnit.SECONDS))
                            throw new AssertionError("No release");
                          queue.complete(item);
                        } catch (InterruptedException e) {
                          Thread.currentThread().interrupt();
                          throw new IllegalStateException(e);
                        } finally {
                          active.decrementAndGet();
                        }
                      }));
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      lane.renew(90);
      assertEquals(16, queue.claim("L", 101, 100, 100).size());
      release.countDown();
      assertEquals(4, (int) run.get(5, TimeUnit.SECONDS));
      assertEquals(2, peak.get());
      assertEquals(4, queue.count("DONE"));
    } finally {
      release.countDown();
      caller.shutdownNow();
    }
  }
  /** Broker 阻塞只占发送通道；到期检查继续完成，租户上下文在各线程中明确建立。 */
  @Test
  public void slowPublisherDoesNotBlockDeadlineAndKeepsTenant() throws Exception {
    Database db = PlatformTest.database();
    DurableQueue q = new DurableQueue(db);
    ScheduledWork work = new ScheduledWork();
    work.eventId = "case-deadline:mq";
    work.caseId = "mq";
    work.kind = ScheduledWork.Kind.CASE_DEADLINE;
    work.executeAt = 1;
    db.tx(
        c -> {
          q.enqueue(c, ValidationService.ROCKETMQ_OUTBOUND, "mq", Json.write(work), 1);
          q.enqueueReference(c, ValidationService.DEADLINE, "case-deadline:none", "none", null, 1);
          return null;
        });
    CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
    AtomicReference<String> tenant = new AtomicReference<>();
    ValidationService service =
        new ValidationService(db, System::currentTimeMillis, SchedulingMode.ROCKETMQ);
    ExecutorService caller = Executors.newFixedThreadPool(2);
    try (PlatformWorker worker =
        new PlatformWorker(
            db,
            service,
            new RuleOperatorRegistry(),
            w -> {
              tenant.set(TenantContext.current());
              entered.countDown();
              if (!release.await(5, TimeUnit.SECONDS))
                throw new IllegalStateException("No release");
            },
            2,
            "tenant-a")) {
      Future<?> send = caller.submit(() -> worker.publishScheduled(1));
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      caller.submit(() -> worker.expireDue(1)).get(5, TimeUnit.SECONDS);
      assertEquals(1, q.count("DONE"));
      assertEquals("tenant-a", tenant.get());
      release.countDown();
      send.get(5, TimeUnit.SECONDS);
      assertEquals(2, q.count("DONE"));
    } finally {
      release.countDown();
      caller.shutdownNow();
    }
  }
  /** 成功实例到期无需加载采集 JSON；破坏仅完整加载所需的表后，轻量跳过仍可完成。 */
  @Test
  public void completedDeadlineDoesNotLoadEvidence() {
    PlatformTest p = new PlatformTest();
    p.setup();
    p.plan();
    CaseView cv = p.submit("PASS");
    p.all(cv, CheckStatus.PASS);
    p.db.tx(
        c -> {
          c.createStatement().execute("DROP TABLE validation_evidence");
          return null;
        });
    p.service.expireCase(cv.caseId, cv.deadlineAt);
    for (TaskState task : cv.tasks.values())
      p.service.expireTask(task.task.taskId, task.task.deadlineAt);
  }
  /** 通过真实 JDBC prepareStatement 计数确认大批领取不退化成逐条 SQL 往返。 */
  @Test
  public void nonEmptyBatchUsesThreeStatements() {
    AtomicInteger statements = new AtomicInteger();
    String url = "jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
    Database db =
        new Database(
            () -> {
              java.sql.Connection raw = java.sql.DriverManager.getConnection(url, "sa", "");
              return (java.sql.Connection)
                  java.lang.reflect.Proxy.newProxyInstance(
                      getClass().getClassLoader(),
                      new Class<?>[] {java.sql.Connection.class},
                      (proxy, method, args) -> {
                        if (method.getName().equals("prepareStatement"))
                          statements.incrementAndGet();
                        try {
                          return method.invoke(raw, args);
                        } catch (java.lang.reflect.InvocationTargetException e) {
                          throw e.getCause();
                        }
                      });
            });
    db.initialize("/schema.sql");
    DurableQueue queue = new DurableQueue(db);
    enqueue(db, queue, "SQL", 100, 1);
    statements.set(0);
    assertEquals(100, queue.claim("SQL", 1, 100, 100).size());
    assertEquals(3, statements.get());
    statements.set(0);
    assertTrue(queue.claim("SQL", 1, 100, 100).isEmpty());
    assertEquals(1, statements.get());
  }
  /** 实际 Boot Binder 使用同一属性名称配置分桶、执行容量和清理保留期。 */
  @Test
  public void springPropertiesBindSchedulingOptions() {
    Map<String, Object> values = new HashMap<>();
    values.put("validation.server.work-scheduling.bucket-from", "128");
    values.put("validation.server.work-scheduling.deadline-threads", "8");
    values.put("validation.server.work-scheduling.claim-mode", "SKIP_LOCKED");
    org.springframework.boot.context.properties.bind.Binder binder =
        new org.springframework.boot.context.properties.bind.Binder(
            new org.springframework.boot.context.properties.source.MapConfigurationPropertySource(
                values));
    io.reconcile.server.config.ValidationServerProperties properties =
        binder
            .bind(
                "validation.server",
                org.springframework.boot.context.properties.bind.Bindable.of(
                    io.reconcile.server.config.ValidationServerProperties.class))
            .get();
    WorkSchedulingOptions options = properties.getWorkScheduling().snapshot();
    assertEquals(128, options.getBucketFrom());
    assertEquals(8, options.getDeadlineThreads());
    assertEquals(QueueClaimOptions.Mode.SKIP_LOCKED, options.getClaimMode());
  }
}
