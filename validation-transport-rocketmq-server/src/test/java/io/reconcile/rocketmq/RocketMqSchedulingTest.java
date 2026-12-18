package io.reconcile.rocketmq;

import static org.junit.Assert.*;

import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.security.Signatures;
import io.reconcile.api.support.Json;
import io.reconcile.engine.operator.RuleOperatorRegistry;
import io.reconcile.rocketmq.server.schedule.RocketMqScheduleListener;
import io.reconcile.rocketmq.server.schedule.RocketMqScheduleTransport;
import io.reconcile.server.config.ValidationServerConfiguration;
import io.reconcile.server.config.ValidationServerProperties;
import io.reconcile.server.schedule.PlatformWorker;
import io.reconcile.server.schedule.ScheduledWork;
import io.reconcile.server.schedule.SchedulingMode;
import io.reconcile.server.service.ValidationService;
import io.reconcile.store.Database;
import io.reconcile.store.queue.DurableQueue;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.apache.rocketmq.common.message.Message;
import org.junit.*;

/** 使用真实平台事务和 H2 验证内部调度协议；消息客户端用捕获器替代，不连接 Broker。 */
public class RocketMqSchedulingTest {
  /** 仅用于测试的签名密钥。 */
  private static final String SECRET = "test-platform-signing-secret";
  /** 每个测试独立的内存数据库。 */
  private Database db;
  /** 可前推的事件时钟，避免测试等待真实超时。 */
  private AtomicLong now;
  /** 当前测试的平台事务入口。 */
  private ValidationService service;
  /** 记录已确认提交的消息。 */
  private final List<Message> messages = new ArrayList<>();
  /** 对应消息请求的投递时刻，0 代表普通消息。 */
  private final List<Long> deliveryTimes = new ArrayList<>();
  /** 测试结束时释放执行线程资源。 */
  private PlatformWorker worker;

  /** 创建固定单边校验计划，规则由平台执行。 */
  private ScenePlan plan() {
    ScenePlan p = new ScenePlan();
    p.appId = "trade-source";
    p.sceneId = "LIMIT_CHECK";
    p.planId = "schedule-test";
    p.validationType = ValidationType.SINGLE_VALIDATE;
    p.sources.put("CANDIDATE", p.appId);
    ExecutorSpec executor = new ExecutorSpec();
    executor.executorRef = "platform";
    executor.principal = "platform";
    executor.timeoutMs = 300000;
    p.executors.put("platform", executor);
    CheckSpec check = new CheckSpec();
    check.checkId = "allowed-present";
    check.validatorId = "BUILTIN";
    check.executorRef = "platform";
    check.ruleType = "EXISTS";
    check.required = true;
    check.params =
        Json.tree(Collections.singletonMap("actualPath", "/results/CANDIDATE/result/allowed"));
    p.checks.add(check);
    return p;
  }

  /** 构造唯一采集事件，固定关联键保证一个用例内归到同一实例。 */
  private EvidenceEvent evidence() {
    EvidenceEvent e = new EvidenceEvent();
    e.eventId = UUID.randomUUID().toString();
    e.appId = "trade-source";
    e.sceneId = "LIMIT_CHECK";
    e.planId = "schedule-test";
    e.runId = "run";
    e.matchKey = "limit-request";
    e.side = "CANDIDATE";
    e.result = Json.tree(Collections.singletonMap("allowed", false));
    e.input = Json.tree(Collections.singletonMap("requestedTimes", 1));
    e.evidence = Json.tree(Collections.singletonMap("usedTimes", 3));
    e.observedAt = now.get();
    return e;
  }

  /** 初始化独立数据源和 ROCKETMQ 模式，默认不启动任何后台轮询。 */
  @Before
  public void setup() {
    db = Database.driver("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
    db.initialize("/schema.sql");
    now = new AtomicLong(System.currentTimeMillis());
    service = new ValidationService(db, now::get, SchedulingMode.ROCKETMQ);
    service.registerScene("admin", plan());
  }

  /** 关闭本测试创建的 Worker；数据库隔离且不使用本机 MySQL。 */
  @After
  public void cleanup() {
    if (worker != null) worker.close();
  }

  /** 创建消息捕获适配器，同时校验普通和延迟主题分流。 */
  private RocketMqScheduleTransport transport() {
    return new RocketMqScheduleTransport(
        (message, at) -> {
          messages.add(message);
          deliveryTimes.add(at);
        },
        "platform-dispatch",
        "platform-deadline",
        SECRET);
  }

  /** 提交后只登记发送项；转发普通任务、消费并重投后结果保持幂等。 */
  @Test
  public void committedWorkPublishesAndConsumerExecutesPlatformRules() throws Exception {
    worker = new PlatformWorker(db, service, new RuleOperatorRegistry(), transport());
    Receipt receipt = service.submitEvidence("trade-source", evidence());
    assertTrue(messages.isEmpty());
    assertEquals(3, new DurableQueue(db).count("PENDING"));
    assertTrue(
        new DurableQueue(db).claim(ValidationService.DISPATCH, now.get(), 10, 1000).isEmpty());
    worker.publishScheduled(now.get());
    assertEquals(3, messages.size());
    assertEquals(3, new DurableQueue(db).count("DONE"));
    Message dispatch = null;
    for (int i = 0; i < messages.size(); i++) {
      ScheduledWork work = decode(messages.get(i));
      if (work.kind == ScheduledWork.Kind.DISPATCH) {
        dispatch = messages.get(i);
        assertEquals("platform-dispatch", dispatch.getTopic());
        assertEquals(Long.valueOf(0), deliveryTimes.get(i));
      } else {
        assertEquals("platform-deadline", messages.get(i).getTopic());
        assertEquals(Long.valueOf(work.executeAt), deliveryTimes.get(i));
        assertTrue(work.executeAt > now.get());
      }
    }
    assertNotNull(dispatch);
    RocketMqScheduleListener listener = new RocketMqScheduleListener(worker, SECRET, now::get);
    listener.onMessage(Collections.singletonList(dispatch));
    CaseView view = service.queryCase("trade-source", receipt.id);
    assertEquals("PASS", view.status);
    long seq = view.eventSeq;
    listener.onMessage(Collections.singletonList(dispatch));
    assertEquals(seq, service.queryCase("trade-source", receipt.id).eventSeq);
  }

  /** 发送失败仍是待发状态；重试复用同一事件编号。 */
  @Test
  public void sendFailureRemainsPendingAndRetriesSameEvent() {
    List<String> attempts = new ArrayList<>();
    worker =
        new PlatformWorker(
            db,
            service,
            new RuleOperatorRegistry(),
            work -> {
              attempts.add(work.eventId);
              if (attempts.size() == 1) throw new IllegalStateException("Broker unavailable");
            });
    service.openCase("trade-source", evidence());
    worker.publishScheduled(now.get());
    assertEquals(1, new DurableQueue(db).count("PENDING"));
    worker.publishScheduled(System.currentTimeMillis() + 2000);
    assertEquals(2, attempts.size());
    assertEquals(attempts.get(0), attempts.get(1));
    assertEquals(1, new DurableQueue(db).count("DONE"));
  }

  /** 提前消息请求重投，到期才记缺边，重复到期消息不增加结果流水。 */
  @Test
  public void deadlineRejectsEarlyDeliveryAndExpiresIdempotently() throws Exception {
    worker = new PlatformWorker(db, service, new RuleOperatorRegistry(), transport());
    Receipt receipt = service.openCase("trade-source", evidence());
    worker.publishScheduled(now.get());
    Message message = messages.get(0);
    RocketMqScheduleListener listener = new RocketMqScheduleListener(worker, SECRET, now::get);
    try {
      listener.onMessage(Collections.singletonList(message));
      fail("early deadline accepted");
    } catch (IllegalStateException expected) {
      assertTrue(expected.getMessage().contains("early"));
    }
    assertEquals("WAIT", service.queryCase("trade-source", receipt.id).status);
    now.set(decode(message).executeAt);
    listener.onMessage(Collections.singletonList(message));
    CaseView view = service.queryCase("trade-source", receipt.id);
    assertEquals("MISSING", view.status);
    listener.onMessage(Collections.singletonList(message));
    assertEquals(view.eventSeq, service.queryCase("trade-source", receipt.id).eventSeq);
  }

  /** 任务未执行时，到期消息持久化 TIMEOUT 并产生 ERROR 汇总。 */
  @Test
  public void taskDeadlineExpiresUnreportedTask() throws Exception {
    worker = new PlatformWorker(db, service, new RuleOperatorRegistry(), transport());
    Receipt receipt = service.submitEvidence("trade-source", evidence());
    worker.publishScheduled(now.get());
    for (Message message : messages) {
      ScheduledWork work = decode(message);
      if (work.kind != ScheduledWork.Kind.TASK_DEADLINE) continue;
      now.set(work.executeAt);
      new RocketMqScheduleListener(worker, SECRET, now::get)
          .onMessage(Collections.singletonList(message));
    }
    CaseView view = service.queryCase("trade-source", receipt.id);
    assertEquals("TIMEOUT", view.tasks.values().iterator().next().status);
    assertEquals("ERROR", view.status);
  }

  /** 未经平台签名的消息不得触发数据库状态修改。 */
  @Test
  public void invalidSignatureIsRejected() throws Exception {
    worker = new PlatformWorker(db, service, new RuleOperatorRegistry(), transport());
    service.openCase("trade-source", evidence());
    worker.publishScheduled(now.get());
    try {
      new RocketMqScheduleListener(worker, "another-platform-secret", now::get).onMessage(messages);
      fail("Invalid signature accepted");
    } catch (ProtocolException expected) {
      assertEquals(403, expected.status);
    }
  }

  /** 防止只改配置后静默停掉任务处理；未提供发送器必须明确失败。 */
  @Test
  public void rocketmqModeRequiresTransport() {
    try {
      worker = new PlatformWorker(db, service);
      fail("missing transport accepted");
    } catch (IllegalStateException expected) {
      assertTrue(expected.getMessage().contains("PlatformScheduleTransport"));
    }
  }

  /** 默认构造与配置仍走 MySQL，原有任务和到期队列可以直接领取。 */
  @Test
  public void mysqlRemainsDefault() {
    assertEquals(SchedulingMode.MYSQL, new ValidationServerProperties().getSchedulingMode());
    service = new ValidationService(db, now::get);
    service.submitEvidence("trade-source", evidence());
    DurableQueue queue = new DurableQueue(db);
    assertEquals(1, queue.claim(ValidationService.DISPATCH, now.get(), 10, 1000).size());
    assertEquals(2, queue.claim(ValidationService.DEADLINE, now.get() + 400000, 10, 1000).size());
    assertTrue(queue.claim(ValidationService.ROCKETMQ_OUTBOUND, now.get(), 10, 1000).isEmpty());
    worker = new PlatformWorker(db, service);
  }

  /** 调度登记失败时实例一并回滚，解除故障后可用同一事件重试，不产生残留发送项。 */
  @Test
  public void registrationFailureRollsBackCaseAndCanRetry() {
    db.tx(
        c -> {
          try (java.sql.Statement statement = c.createStatement()) {
            statement.execute(
                "ALTER TABLE durable_work ADD CONSTRAINT reject_outbound CHECK (queue_name <> 'ROCKETMQ_OUTBOUND')");
          }
          return null;
        });
    EvidenceEvent event = evidence();
    try {
      service.submitEvidence("trade-source", event);
      fail("Expected queue registration failure");
    } catch (RuntimeException expected) {
      assertEquals(
          Long.valueOf(0),
          db.tx(
              c -> {
                try (java.sql.Statement statement = c.createStatement();
                    java.sql.ResultSet rows =
                        statement.executeQuery("SELECT COUNT(*) FROM validation_case")) {
                  rows.next();
                  return rows.getLong(1);
                }
              }));
    }
    assertEquals(0, new DurableQueue(db).count("PENDING"));
    db.tx(
        c -> {
          try (java.sql.Statement statement = c.createStatement()) {
            statement.execute("ALTER TABLE durable_work DROP CONSTRAINT reject_outbound");
          }
          return null;
        });
    assertEquals("ACCEPTED", service.submitEvidence("trade-source", event).status);
    assertEquals(3, new DurableQueue(db).count("PENDING"));
  }

  /** 普通 Spring 容器按统一配置注入服务，并由配置类选取唯一消息适配器。 */
  @Test
  public void springWiringUsesConfiguredSchedulingMode() {
    try (org.springframework.context.annotation.AnnotationConfigApplicationContext context =
        new org.springframework.context.annotation.AnnotationConfigApplicationContext()) {
      ValidationServerProperties properties = new ValidationServerProperties();
      properties.setSchedulingMode(SchedulingMode.ROCKETMQ);
      context.getBeanFactory().registerSingleton("platformDatabase", db);
      context.getBeanFactory().registerSingleton("validationServerProperties", properties);
      context.register(ValidationService.class);
      context.refresh();
      ValidationService injected = context.getBean(ValidationService.class);
      assertEquals(SchedulingMode.ROCKETMQ, injected.schedulingMode());
      ValidationServerConfiguration configuration = new ValidationServerConfiguration();
      try {
        worker =
            configuration.platformWorker(
                db, injected, properties, new RuleOperatorRegistry(), context);
        fail("Missing Spring transport accepted");
      } catch (IllegalStateException expected) {
        assertTrue(expected.getMessage().contains("exactly one"));
      }
      context.getBeanFactory().registerSingleton("scheduleTransport", transport());
      worker =
          configuration.platformWorker(
              db, injected, properties, new RuleOperatorRegistry(), context);
      assertNotNull(worker);
    }
  }

  /** 解码并验证捕获消息中固定的签名载荷。 */
  private ScheduledWork decode(Message message) {
    SignedMessage signed =
        Json.read(new String(message.getBody(), StandardCharsets.UTF_8), SignedMessage.class);
    assertTrue(Signatures.verify(signed, SECRET));
    return Json.read(signed.body, ScheduledWork.class);
  }
}
