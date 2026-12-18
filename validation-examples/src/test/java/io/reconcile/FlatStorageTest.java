package io.reconcile;

import static org.junit.Assert.*;

import com.fasterxml.jackson.databind.JsonNode;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.support.Json;
import io.reconcile.server.service.ValidationService;
import io.reconcile.store.Database;
import io.reconcile.store.entity.StorageRows.*;
import io.reconcile.store.mapper.PlatformSqlMapper;
import io.reconcile.store.repository.RelationalStore;
import java.sql.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;

/** 直接检查真实数据库字段及跨表装配，防止仅增加列却继续依赖整段JSON。 */
public class FlatStorageTest {
  /** 构造只需要平台执行器的限次双边方案。 */
  private ScenePlan plan() {
    ScenePlan p = new ScenePlan();
    p.appId = "trade-source";
    p.sceneId = "LIMIT_CHECK";
    p.planId = "flat-limit";
    p.validationType = ValidationType.PAIR_COMPARE;
    p.evidenceTimeoutMs = 1000;
    p.sources.put("BASELINE", "trade-source");
    p.sources.put("CANDIDATE", "trade-source");
    ExecutorSpec executor = new ExecutorSpec();
    executor.executorRef = "platform";
    executor.principal = "platform";
    p.executors.put("platform", executor);
    CheckSpec rule = new CheckSpec();
    rule.checkId = "limit-decision";
    rule.mode = RuleMode.FIELD_COMPARE;
    rule.ruleType = "EQ";
    rule.params =
        Json.read(
            "{\"left\":{\"side\":\"BASELINE\",\"path\":\"/result/allowed\"},\"right\":{\"side\":\"CANDIDATE\",\"path\":\"/result/allowed\"}}",
            JsonNode.class);
    p.checks.add(rule);
    return p;
  }
  /** 同业务键同轮次，两侧使用不同事件编号。 */
  private EvidenceEvent evidence(ScenePlan p, String side, boolean allowed) {
    EvidenceEvent e = new EvidenceEvent();
    e.appId = p.appId;
    e.sceneId = p.sceneId;
    e.planId = p.planId;
    e.runId = "request-run";
    e.matchKey = "limit-request-100";
    e.eventId = UUID.randomUUID().toString();
    e.side = side;
    e.observedAt = 100;
    e.input = Json.read("{\"requestedTimes\":1}", JsonNode.class);
    e.result = Json.tree(Collections.singletonMap("allowed", allowed));
    e.evidence = Json.read("{\"usedTimes\":3,\"limitTimes\":3}", JsonNode.class);
    return e;
  }
  /** 构造可明确核对实际值、期望值和原因码的完整回报。 */
  private ValidationReport report(ValidationTask t, boolean pass) {
    ValidationReport r = ValidationReport.forTask(t);
    r.costMs = 17;
    CheckResult c =
        CheckResult.of(
            t.checks.get(0).checkId,
            pass ? CheckStatus.PASS : CheckStatus.FAIL,
            pass ? "EQUAL" : "LIMIT_DIFFERENCE");
    c.actual = Json.tree(true);
    c.expected = Json.tree(false);
    c.message = "限次放行结果检查";
    r.checks.add(c);
    return r;
  }
  /** 所有表均不再使用body等聚合列，采集和检查结果可以直接按SQL查阅。 */
  @Test
  public void explicitColumnsStoreBothSidesAndEachCheck() {
    Database db = PlatformTest.database();
    ValidationService service = new ValidationService(db);
    ScenePlan p = plan();
    service.registerScene("admin", p);
    String id = service.submitEvidence(p.appId, evidence(p, "BASELINE", false)).id;
    service.submitEvidence(p.appId, evidence(p, "CANDIDATE", true));
    ValidationTask task = service.queryCase(p.appId, id).tasks.values().iterator().next().task;
    ValidationReport report = report(task, false);
    service.reportValidation("platform", report);
    service.reportValidation("platform", report);
    db.tx(
        c -> {
          try (ResultSet columns = c.getMetaData().getColumns(null, null, "%", "%")) {
            while (columns.next()) {
              String table = columns.getString("TABLE_NAME").toLowerCase(Locale.ROOT);
              if (!Arrays.asList(
                      "scene_plan",
                      "validation_case",
                      "validation_evidence",
                      "validation_task",
                      "validation_check_result",
                      "validation_outcome",
                      "validation_finding",
                      "durable_work",
                      "sdk_execution")
                  .contains(table)) continue;
              assertFalse(
                  Arrays.asList("body", "task_body", "report_body")
                      .contains(columns.getString("COLUMN_NAME").toLowerCase(Locale.ROOT)));
            }
          }
          try (PreparedStatement s =
              c.prepareStatement(
                  "SELECT side,input_json,result_json,context_json,principal FROM validation_evidence WHERE case_id=? ORDER BY side")) {
            s.setString(1, id);
            try (ResultSet r = s.executeQuery()) {
              assertTrue(r.next());
              assertEquals("BASELINE", r.getString(1));
              assertFalse(Json.read(r.getString(3), JsonNode.class).path("allowed").asBoolean());
              assertEquals(3, Json.read(r.getString(4), JsonNode.class).path("usedTimes").asInt());
              assertTrue(r.next());
              assertEquals("CANDIDATE", r.getString(1));
              assertTrue(Json.read(r.getString(3), JsonNode.class).path("allowed").asBoolean());
              assertFalse(r.next());
            }
          }
          try (PreparedStatement s =
              c.prepareStatement(
                  "SELECT status,reason_code,actual_json,expected_json,rule_id FROM validation_check_result WHERE case_id=?")) {
            s.setString(1, id);
            try (ResultSet r = s.executeQuery()) {
              assertTrue(r.next());
              assertEquals("FAIL", r.getString(1));
              assertEquals("LIMIT_DIFFERENCE", r.getString(2));
              assertEquals("true", r.getString(3));
              assertEquals("false", r.getString(4));
              assertNotNull(r.getString(5));
              assertFalse(r.next());
            }
          }
          try (PreparedStatement s =
              c.prepareStatement(
                  "SELECT payload_json,case_id,task_id FROM durable_work WHERE queue_name='DISPATCH'")) {
            try (ResultSet r = s.executeQuery()) {
              assertTrue(r.next());
              assertNull(r.getString(1));
              assertEquals(id, r.getString(2));
              assertEquals(task.taskId, r.getString(3));
            }
          }
          return null;
        });
    ValidationService restarted = new ValidationService(db);
    assertEquals("DIFF", restarted.queryCase(p.appId, id).status);
    assertEquals(
        "FAIL",
        restarted.queryCase(p.appId, id).tasks.get(task.taskId).report.checks.get(0).status.name());
  }
  /** 修改后的规则使用新内容编号，Lua正文从表达式中拆出后仍能完整装配。 */
  @Test
  public void ruleDefinitionsAreImmutableReusableAndScriptIsSeparate() {
    Database db = PlatformTest.database();
    ValidationService service = new ValidationService(db);
    ScenePlan p = plan();
    p.executors.get("platform").type = ExecutorType.SCRIPT;
    p.checks.get(0).params = Json.read("{\"script\":\"return true\",\"limit\":3}", JsonNode.class);
    service.registerScene("admin", p);
    service.registerScene("admin", p);
    ScenePlan same = Json.copy(p, ScenePlan.class);
    same.planId = "another-plan";
    service.registerScene("admin", same);
    ScenePlan changed = Json.copy(p, ScenePlan.class);
    changed.planId = "changed-plan";
    ((com.fasterxml.jackson.databind.node.ObjectNode) changed.checks.get(0).params)
        .put("script", "return false");
    service.registerScene("admin", changed);
    db.tx(
        c -> {
          RelationalStore store = new RelationalStore(db);
          assertEquals(
              Json.digest(p),
              Json.digest(store.plan(RelationalStore.planKey(p.appId, p.sceneId, p.planId))));
          PlatformSqlMapper mapper = db.mapper(PlatformSqlMapper.class);
          BindingRow old =
              mapper.bindings(RelationalStore.planKey(p.appId, p.sceneId, p.planId)).get(0);
          assertEquals(
              old.ruleId,
              mapper
                  .bindings(RelationalStore.planKey(same.appId, same.sceneId, same.planId))
                  .get(0)
                  .ruleId);
          assertNotEquals(
              old.ruleId,
              mapper
                  .bindings(RelationalStore.planKey(changed.appId, changed.sceneId, changed.planId))
                  .get(0)
                  .ruleId);
          RuleRow rule = mapper.rule(old.ruleId);
          assertEquals("return true", rule.scriptContent);
          assertFalse(Json.read(rule.expressionJson, JsonNode.class).has("script"));
          return null;
        });
  }
  /** 迟到数据及后来报告不会污染缺边和等待时刻的历史快照。 */
  @Test
  public void outcomeHistoryNeverReadsFutureEvidenceOrReports() {
    Database db = PlatformTest.database();
    AtomicLong clock = new AtomicLong(10000);
    ValidationService service = new ValidationService(db, clock::get);
    ScenePlan p = plan();
    service.registerScene("admin", p);
    String id = service.submitEvidence(p.appId, evidence(p, "BASELINE", false)).id;
    clock.set(12000);
    service.expireCase(id, clock.get());
    service.submitEvidence(p.appId, evidence(p, "CANDIDATE", true));
    ValidationTask task = service.queryCase(p.appId, id).tasks.values().iterator().next().task;
    service.reportValidation("platform", report(task, false));
    List<JsonNode> events = service.outcomes("admin", 0, 100);
    assertEquals(3, events.size());
    JsonNode missing = events.get(0).path("outcome"),
        wait = events.get(1).path("outcome"),
        diff = events.get(2).path("outcome");
    assertEquals("MISSING", missing.path("status").asText());
    assertEquals(1, missing.path("results").size());
    assertEquals(0, missing.path("tasks").size());
    assertEquals("WAIT", wait.path("status").asText());
    assertTrue(wait.path("tasks").path(task.taskId).path("report").isNull());
    assertEquals("DIFF", diff.path("status").asText());
    assertEquals(
        "FAIL",
        diff.path("tasks")
            .path(task.taskId)
            .path("report")
            .path("checks")
            .get(0)
            .path("status")
            .asText());
  }
  /** 处理状态、复验证明与历史行为为独立列，处理不会覆盖原规则结果。 */
  @Test
  public void findingResolutionAndAuditAreStoredInColumns() {
    Database db = PlatformTest.database();
    ValidationService service = new ValidationService(db);
    ScenePlan p = plan();
    service.registerScene("admin", p);
    String id = service.submitEvidence(p.appId, evidence(p, "BASELINE", false)).id;
    service.submitEvidence(p.appId, evidence(p, "CANDIDATE", true));
    ValidationTask task = service.queryCase(p.appId, id).tasks.values().iterator().next().task;
    service.reportValidation("platform", report(task, false));
    String verified = null;
    for (String side : Arrays.asList("BASELINE", "CANDIDATE")) {
      EvidenceEvent e = evidence(p, side, false);
      e.runId = "recheck";
      verified = service.submitEvidence(p.appId, e).id;
    }
    ValidationTask retry =
        service.queryCase(p.appId, verified).tasks.values().iterator().next().task;
    service.reportValidation("platform", report(retry, true));
    Handling handling = new Handling();
    handling.caseId = id;
    handling.resolution = "FIXED";
    handling.note = "限次判断修复后复验通过";
    handling.verifiedCaseId = verified;
    service.handleFinding(p.appId, handling);
    db.tx(
        c -> {
          PlatformSqlMapper mapper = db.mapper(PlatformSqlMapper.class);
          FindingRow f = mapper.finding(id);
          assertEquals("DIFF", f.status);
          assertEquals("FIXED", f.resolution);
          assertEquals(handling.verifiedCaseId, f.verifiedCaseId);
          List<HistoryRow> history = mapper.history(id);
          assertEquals(2, history.size());
          assertEquals("HANDLE", history.get(1).action);
          assertEquals("FIXED", history.get(1).resolution);
          assertEquals("FAIL", mapper.checks(task.taskId).get(0).status);
          return null;
        });
  }
  /** 方案子表写入失败时整组回滚，不能留下只发布一半的配置。 */
  @Test
  public void multiTablePlanWriteRollsBackTogether() {
    Database db = PlatformTest.database();
    ScenePlan p = plan();
    try {
      db.tx(
          c -> {
            new RelationalStore(db).insertPlan(p, 100);
            throw new IllegalStateException("rollback-check");
          });
      fail();
    } catch (IllegalStateException expected) {
      assertEquals("rollback-check", expected.getMessage());
    }
    db.tx(
        c -> {
          PlatformSqlMapper m = db.mapper(PlatformSqlMapper.class);
          String key = RelationalStore.planKey(p.appId, p.sceneId, p.planId);
          assertNull(m.plan(key));
          assertTrue(m.bindings(key).isEmpty());
          assertTrue(m.sources(key).isEmpty());
          assertTrue(m.executors(key).isEmpty());
          return null;
        });
    new ValidationService(db).registerScene("admin", p);
  }
  /** MySQL脚本也在H2兼容模式解析并跑一次真实入库，补足两个DDL文件的差异验证。 */
  @Test
  public void mysqlDdlWorksInCompatibilityMode() {
    Database db =
        Database.driver(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
    db.initialize("/schema-mysql.sql");
    ValidationService service = new ValidationService(db);
    ScenePlan p = plan();
    service.registerScene("admin", p);
    String id = service.submitEvidence(p.appId, evidence(p, "BASELINE", false)).id;
    assertEquals(1, service.queryCase(p.appId, id).results.size());
  }
  /** 旧库初始化明确失败并保留原行，禁止CREATE IF NOT EXISTS形成混合结构。 */
  @Test
  public void legacySchemaIsRejectedWithoutChangingData() {
    Database db =
        Database.driver("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
    db.tx(
        c -> {
          try (Statement statement = c.createStatement()) {
            statement.execute(
                "CREATE TABLE scene_plan(plan_key VARCHAR(64) PRIMARY KEY, body TEXT NOT NULL)");
            statement.execute("INSERT INTO scene_plan VALUES('retained','{}')");
          }
          return null;
        });
    try {
      db.initialize("/schema.sql");
      fail("Legacy schema must be rejected");
    } catch (IllegalStateException expected) {
      assertTrue(expected.getMessage().contains("Legacy aggregate schema"));
    }
    db.tx(
        c -> {
          try (Statement statement = c.createStatement();
              ResultSet r =
                  statement.executeQuery("SELECT body FROM scene_plan WHERE plan_key='retained'")) {
            assertTrue(r.next());
            assertEquals("{}", r.getString(1));
          }
          return null;
        });
  }
}
