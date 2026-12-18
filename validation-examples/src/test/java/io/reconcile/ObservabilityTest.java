package io.reconcile;

import static org.junit.Assert.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import io.reconcile.api.http.HttpJsonClient;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.model.ObservabilityModels.*;
import io.reconcile.api.support.Json;
import io.reconcile.remotecompat.LimitExample;
import io.reconcile.server.ServerApplication;
import io.reconcile.server.controller.ObservabilityController;
import io.reconcile.server.controller.VueConsoleController;
import io.reconcile.server.service.ObservabilityService;
import io.reconcile.web.exception.ValidationExceptionHandler;
import io.reconcile.web.security.BearerAuthenticationFilter;
import java.util.*;
import org.junit.*;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 使用真实 H2/MyBatis 及 Spring MVC 验证权限、统计口径、二元游标和处理闭环。 */
public class ObservabilityTest {
  /** 复用真实平台实例与时钟测试装置。 */
  private PlatformTest p;
  /** 被测只读服务。 */
  private ObservabilityService read;
  /** 初始化独立数据库，测试不会连接用户本地 MySQL。 */
  @Before
  public void setup() {
    p = new PlatformTest();
    p.setup();
    read = new ObservabilityService(p.db, p.service);
  }
  /** 默认时间范围覆盖本测试固定的实例创建时刻。 */
  private Query query() {
    Query q = new Query();
    q.appId = "trade-source";
    q.sceneId = "LIMIT_CHECK";
    q.fromAt = p.now.get() - 1000;
    q.toAt = p.now.get() + 1000;
    return q;
  }
  /** 精确断言拒绝的协议状态。 */
  private void rejects(int status, Runnable work) {
    p.rejects(status, work);
  }

  /** 同时间戳分页无重复，不能通过伪造 appId 读取其他租户。 */
  @Test
  public void cursorAndAuthorization() {
    p.plan();
    for (int i = 0; i < 4; i++) p.submit("PASS");
    Query q = query();
    q.limit = 2;
    Page first = read.list("admin", q);
    assertEquals(2, first.rows.size());
    assertNotNull(first.beforeCaseId);
    q.beforeCreatedAt = first.beforeCreatedAt;
    q.beforeCaseId = first.beforeCaseId;
    Page second = read.list("admin", q);
    assertEquals(2, second.rows.size());
    assertNull(second.beforeCaseId);
    Set<String> ids = new HashSet<>();
    first.rows.forEach(r -> ids.add(r.caseId));
    second.rows.forEach(r -> ids.add(r.caseId));
    assertEquals(4, ids.size());
    assertTrue(read.list("other-app", query()).rows.isEmpty());
    assertEquals(0, read.overview("other-app", query()).total);
    rejects(403, () -> read.detail("other-app", first.rows.get(0).caseId));
    assertEquals(4, read.list("platform", query()).rows.size());
    assertFalse(read.detail("platform", first.rows.get(0).caseId).canHandle);
    assertTrue(read.detail("trade-source", first.rows.get(0).caseId).canHandle);
  }

  /** 数据来源即使尚无执行任务也能查询；非来源、非归属应用仍被隔离。 */
  @Test
  public void sourceReadBeforeTaskCreation() {
    ScenePlan plan = LimitExample.plan("http://127.0.0.1:9999");
    plan.sources.put("CANDIDATE", "producer");
    p.service.registerScene("admin", plan);
    EvidenceEvent event = LimitExample.evidence("source", "PASS");
    Receipt r = p.service.openCase(plan.appId, event);
    assertEquals(1, read.list("producer", query()).rows.size());
    assertTrue(read.detail("producer", r.id).instance.tasks.isEmpty());
    assertFalse(read.detail("producer", r.id).canHandle);
    assertTrue(read.list("platform", query()).rows.isEmpty());
  }

  /** 状态变更流水不能重复计实例；规则记录数不能直接当作异常实例数。 */
  @Test
  public void aggregatesAndDetailUseCurrentFacts() {
    p.plan();
    CaseView bad = p.submit("PASS");
    p.all(bad, CheckStatus.FAIL);
    CaseView good = p.submit("REJECT");
    p.all(good, CheckStatus.PASS);
    p.submit("REJECT");
    Overview o = read.overview("admin", query());
    assertEquals(3, o.total);
    assertEquals(2, o.compared);
    assertEquals(0.5, o.differenceRate, 0.0001);
    assertEquals(Long.valueOf(1), o.statuses.get("DIFF"));
    assertEquals(Long.valueOf(1), o.resolutions.get("OPEN"));
    assertEquals(2, o.failures.size());
    for (FailureGroup g : o.failures) {
      assertEquals(1, g.cases);
      assertEquals(1, g.checks);
      assertTrue(g.required);
    }
    assertEquals(3, o.buckets.stream().mapToLong(b -> b.total).sum());
    Query q = query();
    q.checkId = o.failures.get(0).checkId;
    q.reasonCode = "TEST";
    q.checkStatus = "FAIL";
    assertEquals(bad.caseId, read.list("admin", q).rows.get(0).caseId);
    q.reasonCode = null;
    q.reasonCodeMissing = true;
    assertTrue(read.list("admin", q).rows.isEmpty());
    Query noRows = query();
    noRows.sceneId = "NONE";
    assertNull(read.overview("admin", noRows).differenceRate);
  }

  /** 缺数可以在迟到后恢复通过，但仍保留异常处理记录。 */
  @Test
  public void lateEvidencePreservesFindingButNotMissingCount() {
    p.plan();
    EvidenceEvent e = LimitExample.evidence("late", "PASS");
    Receipt receipt = p.service.openCase(e.appId, e);
    long start = p.now.get() - 1000;
    p.now.addAndGet(31000);
    p.service.expireCase(receipt.id, p.now.get());
    e.eventId = UUID.randomUUID().toString();
    p.service.submitEvidence(e.appId, e);
    CaseView cv = p.service.queryCase(e.appId, receipt.id);
    p.all(cv, CheckStatus.PASS);
    Query q = query();
    q.fromAt = start;
    Overview o = read.overview("admin", q);
    assertEquals(1, o.total);
    assertEquals(Long.valueOf(1), o.statuses.get("PASS"));
    assertFalse(o.statuses.containsKey("MISSING"));
    q.findingsOnly = true;
    assertEquals(1, read.list("admin", q).rows.size());
  }

  /** 展示实际/预期值；FIXED 沿用服务端同业务键重验要求，不能手工掩盖原始差异。 */
  @Test
  public void handlingRequiresPassingRevalidation() {
    p.plan();
    CaseView bad = p.submit("PASS");
    for (TaskState state : bad.tasks.values()) {
      ValidationReport report = p.report(state.task, CheckStatus.FAIL);
      report.checks.get(0).expected = Json.tree("REJECT");
      report.checks.get(0).actual = Json.tree("PASS");
      p.service.reportValidation(state.task.principal, report);
    }
    Detail d = read.detail("admin", bad.caseId);
    assertEquals(
        "REJECT",
        d.instance.tasks.values().iterator().next().report.checks.get(0).expected.asText());
    Handling h = new Handling();
    h.caseId = bad.caseId;
    h.resolution = "FIXED";
    h.note = "边界计算已修复";
    try {
      p.service.handleFinding("admin", h);
      fail("Missing verification should fail");
    } catch (IllegalArgumentException expected) {
      /* Existing service maps this to HTTP 422. */
    }
    EvidenceEvent e = LimitExample.evidence(bad.matchKey, "REJECT");
    e.runId = "verified-run";
    String goodId = p.service.submitEvidence(e.appId, e).id;
    p.all(p.service.queryCase(e.appId, goodId), CheckStatus.PASS);
    h.verifiedCaseId = goodId;
    p.service.handleFinding("admin", h);
    assertEquals("DIFF", read.detail("admin", bad.caseId).summary.status);
    assertEquals("FIXED", read.detail("admin", bad.caseId).finding.resolution);
    rejects(403, () -> p.service.handleFinding("platform", h));
  }

  /** 拒绝过宽时间范围、不完整游标和枚举错误，SQL 特殊字符只按普通参数处理。 */
  @Test
  public void invalidQueriesAreRejected() {
    Query q = query();
    q.toAt = q.fromAt + 8L * 86400000;
    rejects(422, () -> read.list("admin", q));
    Query cursor = query();
    cursor.beforeCaseId = "a";
    rejects(422, () -> read.list("admin", cursor));
    Query limit = query();
    limit.limit = 101;
    rejects(422, () -> read.list("admin", limit));
    Query status = query();
    status.status = "INVALID";
    rejects(422, () -> read.overview("admin", status));
    Query injection = query();
    injection.matchKey = "' OR 1=1 --";
    assertTrue(read.list("admin", injection).rows.isEmpty());
    Query negative = query();
    negative.fromAt = -1;
    rejects(422, () -> read.overview("admin", negative));
  }

  /** 超限拒绝整体统计，列表保持可用；测试直接批量建立无规则实例验证边界。 */
  @Test
  public void excessiveRowsNeverReturnPartialDashboard() {
    p.db.tx(
        c -> {
          try (java.sql.PreparedStatement s =
              c.prepareStatement(
                  "INSERT INTO validation_case (case_id,app_id,scene_id,plan_key,plan_id,run_id,stage,match_key,validation_type,status,deadline_at,event_seq,created_at,updated_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
            for (int i = 0; i <= ObservabilityService.MAX_CASES; i++) {
              s.setString(1, Json.digest(i));
              s.setString(2, "trade-source");
              s.setString(3, "LIMIT_CHECK");
              s.setString(4, "unused");
              s.setString(5, "capacity");
              s.setString(6, "run");
              s.setString(7, "CALCULATION");
              s.setString(8, "key");
              s.setString(9, "OBSERVE_ONLY");
              s.setString(10, "OBSERVED");
              s.setLong(11, p.now.get());
              s.setLong(12, 0);
              s.setLong(13, p.now.get());
              s.setLong(14, p.now.get());
              s.addBatch();
            }
            s.executeBatch();
          }
          return null;
        });
    rejects(422, () -> read.overview("admin", query()));
    assertEquals(50, read.list("admin", query()).rows.size());
  }

  /** MVC 端到端认证和 DTO 编解码；请求体不接受伪造 principal。 */
  @Test
  public void mvcEndpointsRequireAuthentication() throws Exception {
    p.plan();
    p.submit("REJECT");
    Map<String, String> tokens = new HashMap<>();
    tokens.put("admin", "observability-test-token");
    MockMvc mvc =
        MockMvcBuilders.standaloneSetup(new ObservabilityController(read))
            .setControllerAdvice(new ValidationExceptionHandler())
            .setMessageConverters(
                new MappingJackson2HttpMessageConverter(
                    new com.fasterxml.jackson.databind.ObjectMapper()))
            .addFilters(new BearerAuthenticationFilter(tokens))
            .build();
    assertEquals(
        401,
        mvc.perform(
                post("/observability/cases")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(Json.write(query())))
            .andReturn()
            .getResponse()
            .getStatus());
    for (String path : Arrays.asList("/observability/cases", "/observability/overview")) {
      MvcResult result =
          mvc.perform(
                  post(path)
                      .header("Authorization", "Bearer observability-test-token")
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(Json.write(query())))
              .andReturn();
      assertEquals(
          result.getResponse().getContentAsString(), 200, result.getResponse().getStatus());
    }
    String forged = Json.write(query()).replaceFirst("\\{", "{\"principal\":\"admin\",");
    assertEquals(
        422,
        mvc.perform(
                post("/observability/cases")
                    .header("Authorization", "Bearer observability-test-token")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(forged))
            .andReturn()
            .getResponse()
            .getStatus());
  }
  /** 双边一致和仅观察的实例在看板中保持不同语义，观察不进入差异率分母。 */
  @Test
  public void pairAndObserveHaveDistinctDenominators() {
    ScenePlan pair = LimitExample.plan("http://127.0.0.1:9999");
    pair.validationType = ValidationType.PAIR_COMPARE;
    pair.sources.put("BASELINE", pair.appId);
    p.service.registerScene("admin", pair);
    EvidenceEvent candidate = LimitExample.evidence("pair", "PASS");
    String id = p.service.submitEvidence(candidate.appId, candidate).id;
    EvidenceEvent baseline = LimitExample.evidence("pair", "PASS");
    baseline.side = "BASELINE";
    p.service.submitEvidence(baseline.appId, baseline);
    p.all(p.service.queryCase(candidate.appId, id), CheckStatus.PASS);
    ScenePlan observe = LimitExample.plan("http://127.0.0.1:9999");
    observe.planId = "observe";
    observe.validationType = ValidationType.OBSERVE_ONLY;
    observe.checks.clear();
    observe.executors.clear();
    p.service.registerScene("admin", observe);
    EvidenceEvent event = LimitExample.evidence("observe", "PASS");
    event.planId = "observe";
    p.service.submitEvidence(event.appId, event);
    Overview o = read.overview("admin", query());
    assertEquals(2, o.total);
    assertEquals(1, o.compared);
    assertEquals(0, o.differenceRate, 0.001);
    assertEquals(Long.valueOf(1), o.statuses.get("MATCH"));
    assertEquals(Long.valueOf(1), o.statuses.get("OBSERVED"));
    assertEquals(2, read.detail("admin", id).instance.results.size());
  }

  /** 使用真正的应用装配和随机 HTTP 端口验证新增 Bean、MVC 路由与打包后的 Vue 资源。 */
  @Test
  public void actualApplicationWiresPagesAndQueries() throws Exception {
    try (org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext context =
        (org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext)
            new org.springframework.boot.builder.SpringApplicationBuilder(ServerApplication.class)
                .run(
                    "--spring.config.location=classpath:/application-example.yml",
                    "--validation.server.initialize-schema=true",
                    "--validation.server.schema=/schema.sql",
                    "--validation.server.db-user=sa",
                    "--validation.server.db-password=",
                    "--server.port=0",
                    "--server.address=127.0.0.1",
                    "--spring.main.banner-mode=off",
                    "--validation.server.jdbc-url=jdbc:h2:mem:observability-"
                        + UUID.randomUUID()
                        + ";DB_CLOSE_DELAY=-1",
                    "--validation.server.tokens.admin=observability-admin-test-token")) {
      String base = "http://127.0.0.1:" + context.getWebServer().getPort();
      HttpJsonClient http = new HttpJsonClient(base, "observability-admin-test-token", 10000);
      io.reconcile.api.model.WorkOperationsModels.Query workQuery =
          new io.reconcile.api.model.WorkOperationsModels.Query();
      workQuery.queue = "DEADLINE";
      workQuery.fromAt = 1;
      workQuery.toAt = 86400000;
      assertTrue(
          http.post(
                  "/operations/work/list",
                  workQuery,
                  io.reconcile.api.model.WorkOperationsModels.Page.class)
              .rows
              .isEmpty());
      assertTrue(http.post("/observability/cases", query(), Page.class).rows.isEmpty());
      assertEquals(0, http.post("/observability/overview", query(), Overview.class).total);
      for (String path : VueConsoleController.PUBLIC_ASSETS) {
        java.net.HttpURLConnection c =
            (java.net.HttpURLConnection) new java.net.URL(base + path).openConnection();
        c.setConnectTimeout(5000);
        c.setReadTimeout(5000);
        try {
          assertEquals(path, 200, c.getResponseCode());
          assertEquals("nosniff", c.getHeaderField("X-Content-Type-Options"));
        } finally {
          c.disconnect();
        }
      }
    }
  }
}
