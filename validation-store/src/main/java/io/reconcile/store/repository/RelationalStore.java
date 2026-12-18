package io.reconcile.store.repository;

import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.support.Json;
import io.reconcile.store.Database;
import io.reconcile.store.archive.*;
import io.reconcile.store.entity.CaseRecord;
import io.reconcile.store.entity.StorageRows.*;
import io.reconcile.store.mapper.CaseMapper;
import io.reconcile.store.mapper.PlatformSqlMapper;
import java.util.*;

/**
 * 关系存储装配器。数据库中的实例、证据、规则、任务和逐条报告独立存储，对外仍装配原有协议对象。 所有读写必须由调用者包在 Database.tx 中；修改实例子表前先取得实例行锁。
 * 方案、规则、终态证据和检查报告不可原地修改，历史认定通过这些不可变记录重建。
 */
public final class RelationalStore {
  /** 同事务的 MyBatis 数据库入口。 */
  private final Database db;
  /** 固定表名与类型化参数的 XML Mapper。 */
  private final PlatformSqlMapper sql;
  /** 绑定数据库；本对象不自行创建事务，避免拆散实例及队列的原子提交。 */
  public RelationalStore(Database db) {
    this.db = db;
    this.sql = db.mapper(PlatformSqlMapper.class);
  }
  /** 应用、场景和方案共同限定不可变配置身份。 */
  public static String planKey(String app, String scene, String plan) {
    return Json.digest(Arrays.asList(app, scene, plan));
  }
  /** 从方案头、来源、执行器和规则关联表重建完整配置；未知方案返回空。 */
  public ScenePlan plan(String key) {
    PlanRow row = sql.plan(key);
    if (row == null) return null;
    ScenePlan p = new ScenePlan();
    p.appId = row.appId;
    p.sceneId = row.sceneId;
    p.planId = row.planId;
    p.validationType = ValidationType.valueOf(row.validationType);
    p.evidenceTimeoutMs = row.evidenceTimeoutMs;
    for (SourceRow source : sql.sources(key)) p.sources.put(source.side, source.principal);
    for (ExecutorRow e : sql.executors(key)) {
      ExecutorSpec x = new ExecutorSpec();
      x.executorRef = e.executorRef;
      x.principal = e.principal;
      x.endpoint = e.endpoint;
      x.type = ExecutorType.valueOf(e.executorType);
      x.timeoutMs = e.timeoutMs;
      p.executors.put(x.executorRef, x);
    }
    for (BindingRow b : sql.bindings(key))
      p.checks.add(check(b.ruleId, b.checkId, b.executorRef, b.requiredFlag));
    return p;
  }
  /** 首次发布拆分存储；调用前必须确认方案不存在，唯一键冲突由外层事务整体重试。 */
  public void insertPlan(ScenePlan p, long now) {
    String key = planKey(p.appId, p.sceneId, p.planId);
    PlanRow row = new PlanRow();
    row.planKey = key;
    row.appId = p.appId;
    row.sceneId = p.sceneId;
    row.planId = p.planId;
    row.validationType = p.validationType.name();
    row.evidenceTimeoutMs = p.evidenceTimeoutMs;
    row.createdAt = now;
    sql.insertPlanRow(row);
    for (Map.Entry<String, String> source : p.sources.entrySet()) {
      SourceRow s = new SourceRow();
      s.planKey = key;
      s.side = source.getKey();
      s.principal = source.getValue();
      sql.insertSourceRow(s);
    }
    for (ExecutorSpec e : p.executors.values()) {
      ExecutorRow r = new ExecutorRow();
      r.planKey = key;
      r.executorRef = e.executorRef;
      r.principal = e.principal;
      r.endpoint = e.endpoint;
      r.executorType = e.type.name();
      r.timeoutMs = e.timeoutMs;
      sql.insertExecutorRow(r);
    }
    int order = 0;
    for (CheckSpec check : p.checks) {
      BindingRow b = new BindingRow();
      b.planKey = key;
      b.checkId = check.checkId;
      b.ruleId = storeRule(p.appId, p.sceneId, check);
      b.executorRef = check.executorRef;
      b.requiredFlag = check.required;
      b.executionOrder = order++;
      sql.insertBindingRow(b);
    }
  }
  /** 按应用、场景及规则内容寻址，跨方案可复用；修改表达式会得到新编号，历史引用不变。 */
  private String storeRule(String app, String scene, CheckSpec check) {
    String key = ruleId(app, scene, check);
    if (sql.rule(key) != null) return key;
    RuleRow r = new RuleRow();
    r.ruleId = key;
    r.appId = app == null ? "__remote__" : app;
    r.sceneId = scene == null ? "__remote__" : scene;
    r.ruleMode = check.mode == null ? null : check.mode.name();
    r.validatorId = check.validatorId;
    r.ruleType = check.ruleType;
    JsonNode expression = check.params == null ? null : check.params.deepCopy();
    if (expression != null && expression.isObject() && expression.path("script").isTextual()) {
      r.scriptContent = expression.get("script").textValue();
      ((ObjectNode) expression).remove("script");
    }
    r.expressionJson = Json.write(expression);
    sql.insertRuleRow(r);
    return key;
  }
  /** 规则编号不包含检查项名称、必需性及执行器引用，这些属于方案关联配置。 */
  private String ruleId(String app, String scene, CheckSpec c) {
    return Json.digest(Arrays.asList(app, scene, c.mode, c.validatorId, c.ruleType, c.params));
  }
  /** 从不可变规则记录与关联字段重建可执行检查项。 */
  private CheckSpec check(String id, String checkId, String executor, boolean required) {
    RuleRow row = sql.rule(id);
    if (row == null) throw new IllegalStateException("Missing immutable rule: " + id);
    CheckSpec c = new CheckSpec();
    c.checkId = checkId;
    c.executorRef = executor;
    c.required = required;
    c.mode = row.ruleMode == null ? null : RuleMode.valueOf(row.ruleMode);
    c.validatorId = row.validatorId;
    c.ruleType = row.ruleType;
    c.params = node(row.expressionJson);
    if (row.scriptContent != null) ((ObjectNode) c.params).put("script", row.scriptContent);
    return c;
  }
  /** 首次创建只有元数据的实例；采集结果随后写入独立的按侧记录。 */
  public void insertCase(CaseView cv, long now) {
    CaseRecord r = caseRecord(cv);
    r.setCreatedAt(now);
    r.setUpdatedAt(now);
    db.mapper(CaseMapper.class).insert(r);
  }
  /** 查询实例，可在修改路径上加行锁；规则及证据均从关系表恢复。 */
  public CaseView loadCase(String id, boolean lock) {
    CaseMapper mapper = db.mapper(CaseMapper.class);
    CaseRecord row = lock ? mapper.lockById(id) : mapper.selectById(id);
    if (row == null) return null;
    CaseView cv = caseView(row);
    ArchivePayload archive = ArchiveReader.read(db, row);
    for (EvidenceRow e : archive == null ? sql.evidence(id) : archive.evidence)
      cv.results.put(e.side, event(e));
    for (TaskRow t : sql.tasks(id)) cv.tasks.put(t.taskId, taskState(t, cv, archive));
    return cv;
  }
  /** 在持有实例行锁的事务中只更新状态列；首次报告逐条写入后不可覆盖。 */
  public void saveCase(CaseView cv, long now) {
    db.mapper(CaseMapper.class)
        .update(
            null,
            new LambdaUpdateWrapper<CaseRecord>()
                .eq(CaseRecord::getCaseId, cv.caseId)
                .set(CaseRecord::getStatus, cv.status)
                .set(CaseRecord::getEventSeq, cv.eventSeq)
                .set(CaseRecord::getUpdatedAt, now));
    for (TaskState state : cv.tasks.values()) {
      TaskRow existing = sql.task(state.task.taskId);
      if (existing == null) throw new IllegalStateException("Missing task row");
      if (existing.reportDigest == null && state.report != null) {
        Map<String, CheckSpec> defs = new HashMap<>();
        for (CheckSpec c : state.task.checks) defs.put(c.checkId, c);
        int order = 0;
        for (CheckResult result : state.report.checks) {
          CheckRow row = checkRow(result);
          row.taskId = state.task.taskId;
          row.caseId = cv.caseId;
          row.ruleId = ruleId(cv.appId, cv.sceneId, defs.get(result.checkId));
          row.resultOrder = order++;
          row.createdAt = now;
          sql.insertCheckRow(row);
        }
      }
      if (!Objects.equals(existing.status, state.status)
          || !Objects.equals(existing.reportDigest, state.reportDigest)) {
        TaskRow row = taskRow(state);
        row.updatedAt = now;
        sql.updateTask(row);
      }
    }
  }
  /** 新数据侧只插入一次；上层在实例锁内验证同侧内容冲突，不覆盖已有证据。 */
  public void insertEvidence(String caseId, EvidenceEvent e, String principal, long now) {
    EvidenceRow row = evidenceRow(e);
    row.caseId = caseId;
    row.principal = principal;
    row.receivedAt = now;
    sql.insertEvidenceRow(row);
  }
  /** 读取去重摘要；账本不存完整业务数据。 */
  public String inboxDigest(String eventKey) {
    InboxRow r = sql.inbox(eventKey);
    return r == null ? null : r.digest;
  }
  /** 将原始事件身份与类别拍平，和实例更新保持同一事务。 */
  public void insertInbox(
      String key,
      String digest,
      String caseId,
      String principal,
      EvidenceEvent e,
      boolean result,
      long now) {
    InboxRow r = new InboxRow();
    r.eventKey = key;
    r.digest = digest;
    r.caseId = caseId;
    r.eventId = e.eventId;
    r.principal = principal;
    r.appId = e.appId;
    r.sceneId = e.sceneId;
    r.side = e.side;
    r.eventType = result ? "RESULT" : "OPEN";
    r.receivedAt = now;
    sql.insertInboxRow(r);
  }
  /** 按执行器组建立任务元数据，规则与证据通过实例的不可变方案及数据侧重建。 */
  public void insertTask(TaskState state, long now) {
    TaskRow r = taskRow(state);
    r.createdAt = now;
    r.updatedAt = now;
    sql.insertTaskRow(r);
  }
  /** 按任务编号定位实例，不需要读取大JSON或扫描实例表。 */
  public String taskCaseId(String id) {
    TaskRow r = sql.task(id);
    return r == null ? null : r.caseId;
  }
  /** 把认定头、当时已到侧、任务状态拆行追加，禁止用当前状态冒充历史快照。 */
  public void insertOutcome(CaseView cv, long now) {
    OutcomeRow r = outcomeRow(cv);
    r.outcomeId = cv.caseId + ":" + cv.eventSeq;
    r.createdAt = now;
    sql.insertOutcomeRow(r);
    for (String side : cv.results.keySet()) {
      OutcomeEvidenceRow x = new OutcomeEvidenceRow();
      x.outcomeId = r.outcomeId;
      x.caseId = cv.caseId;
      x.side = side;
      sql.insertOutcomeEvidenceRow(x);
    }
    for (TaskState state : cv.tasks.values()) {
      OutcomeTaskRow x = outcomeTaskRow(state);
      x.outcomeId = r.outcomeId;
      sql.insertOutcomeTaskRow(x);
    }
  }
  /** 重建指定认定时刻的协议视图，未来才到的数据和报告不会进入该事件。 */
  public CaseView outcome(OutcomeRow r) {
    CaseView cv = outcomeView(r);
    CaseRecord current = db.mapper(CaseMapper.class).selectById(cv.caseId);
    ArchivePayload archive = ArchiveReader.read(db, current);
    cv.archivedAt = current == null ? 0 : current.getArchivedAt();
    Map<String, EvidenceEvent> all = new HashMap<>();
    for (EvidenceRow e : archive == null ? sql.evidence(cv.caseId) : archive.evidence)
      all.put(e.side, event(e));
    for (OutcomeEvidenceRow e : sql.outcomeEvidence(r.outcomeId)) {
      EvidenceEvent original = all.get(e.side);
      if (original == null) throw new IllegalStateException("Missing immutable evidence");
      cv.results.put(e.side, original);
    }
    for (OutcomeTaskRow t : sql.outcomeTasks(r.outcomeId))
      cv.tasks.put(t.taskId, taskState(taskFromOutcome(t), cv, archive));
    return cv;
  }
  /** 从独立列及有序历史记录重建异常处理视图。 */
  public Finding finding(String id) {
    FindingRow r = sql.finding(id);
    if (r == null) return null;
    Finding f = new Finding();
    f.caseId = r.caseId;
    f.status = r.status;
    f.resolution = r.resolution;
    f.owner = r.owner;
    f.note = r.note;
    f.verifiedCaseId = r.verifiedCaseId;
    f.updatedAt = r.updatedAt;
    for (HistoryRow h : sql.history(id)) f.history.add(h.description);
    return f;
  }
  /** 更新异常可查询列，新增历史逐条追加；已存在的历史不重写。 */
  public void saveFinding(Finding f, CaseView cv, String action) {
    FindingRow r = new FindingRow();
    r.caseId = f.caseId;
    r.appId = cv.appId;
    r.sceneId = cv.sceneId;
    r.status = f.status;
    r.resolution = f.resolution;
    r.owner = f.owner;
    r.note = f.note;
    r.verifiedCaseId = f.verifiedCaseId;
    r.updatedAt = f.updatedAt;
    if (sql.finding(f.caseId) == null) sql.insertFindingRow(r);
    else sql.updateFinding(r);
    int start = sql.history(f.caseId).size();
    for (int i = start; i < f.history.size(); i++) {
      HistoryRow h = new HistoryRow();
      h.caseId = f.caseId;
      h.historyOrder = i;
      h.action = f.history.get(i).startsWith("Reopened") ? "REOPEN" : action;
      h.status = f.status;
      h.resolution = f.resolution;
      h.operator = f.owner;
      h.note = f.note;
      h.verifiedCaseId = f.verifiedCaseId;
      h.description = f.history.get(i);
      h.createdAt = f.updatedAt;
      sql.insertHistoryRow(h);
    }
  }
  /** 将任务身份、规则引用、证据与可选报告装配回执行协议。 */
  private TaskState taskState(TaskRow row, CaseView cv, ArchivePayload archive) {
    ValidationTask t = new ValidationTask();
    t.taskId = row.taskId;
    t.caseId = row.caseId;
    t.appId = cv.appId;
    t.sceneId = cv.sceneId;
    t.executorRef = row.executorRef;
    t.principal = row.principal;
    t.planDigest = row.planDigest;
    t.evidenceDigest = row.evidenceDigest;
    t.validationType = cv.plan.validationType;
    t.executor = cv.plan.executors.get(row.executorRef);
    t.deadlineAt = row.deadlineAt;
    for (CheckSpec c : cv.plan.checks) if (row.executorRef.equals(c.executorRef)) t.checks.add(c);
    t.results = new LinkedHashMap<>(cv.results);
    TaskState s = new TaskState();
    s.task = t;
    s.status = row.status;
    s.reportDigest = row.reportDigest;
    if (row.reportDigest != null) {
      s.report = ValidationReport.forTask(t);
      s.report.costMs = row.costMs;
      for (CheckRow c : archive == null ? sql.checks(t.taskId) : archive.checks)
        if (t.taskId.equals(c.taskId)) s.report.checks.add(checkResult(c));
    }
    return s;
  }
  /** 可选远程worker：首次接收任务，把规则、证据、执行元数据分开持久化。 */
  public void insertExecution(ValidationTask t, String digest, long until, String token) {
    ExecutionRow r = new ExecutionRow();
    r.taskId = t.taskId;
    r.digest = digest;
    r.caseId = t.caseId;
    r.appId = t.appId;
    r.sceneId = t.sceneId;
    r.executorRef = t.executorRef;
    r.principal = t.principal;
    r.planDigest = t.planDigest;
    r.evidenceDigest = t.evidenceDigest;
    r.validationType = t.validationType == null ? null : t.validationType.name();
    r.deadlineAt = t.deadlineAt;
    r.state = "RUNNING";
    r.leaseUntil = until;
    r.leaseToken = token;
    r.hasExecutor = t.executor != null;
    if (t.executor != null) {
      r.executorType = t.executor.type == null ? null : t.executor.type.name();
      r.executorPrincipal = t.executor.principal;
      r.executorName = t.executor.executorRef;
      r.endpoint = t.executor.endpoint;
      r.timeoutMs = t.executor.timeoutMs;
    }
    sql.insertExecutionRow(r);
    int order = 0;
    for (CheckSpec check : t.checks) {
      ExecutionRuleRow b = new ExecutionRuleRow();
      b.taskId = t.taskId;
      b.checkId = check.checkId;
      b.ruleId = storeRule(t.appId, t.sceneId, check);
      b.executorRef = check.executorRef;
      b.requiredFlag = check.required;
      b.executionOrder = order++;
      sql.insertExecutionRuleRow(b);
    }
    for (Map.Entry<String, EvidenceEvent> e : t.results.entrySet()) {
      ExecutionEvidenceRow x = executionEvidenceRow(e.getValue());
      x.taskId = t.taskId;
      x.sourceKey = e.getKey();
      sql.insertExecutionEvidenceRow(x);
    }
  }
  /** 读取已完成的远程报告，重复投递复用逐条缓存结果，不重新执行业务规则。 */
  public ValidationReport executionReport(ExecutionRow row) {
    if (row == null || !"DONE".equals(row.state)) return null;
    ValidationReport r = new ValidationReport();
    r.taskId = row.taskId;
    r.caseId = row.caseId;
    r.executorRef = row.executorRef;
    r.planDigest = row.planDigest;
    r.evidenceDigest = row.evidenceDigest;
    r.costMs = row.costMs;
    for (SdkCheckRow c : sql.sdkChecks(row.taskId)) r.checks.add(sdkCheckResult(c));
    return r;
  }
  /** 当前租约持有者原子完成状态及逐条报告，调用者随后在同一事务登记上报工作。 */
  public int completeExecution(ValidationReport report, String token) {
    int changed = sql.completeExecution(report.taskId, token, report.costMs);
    if (changed != 1) return changed;
    int order = 0;
    for (CheckResult c : report.checks) {
      SdkCheckRow row = sdkCheckRow(c);
      row.taskId = report.taskId;
      row.resultOrder = order++;
      sql.insertSdkCheckRow(row);
    }
    return changed;
  }
  /** JSON动态值按原类型还原；SQL NULL与JSON null都代表无额外内容。 */
  private static JsonNode node(String value) {
    return value == null ? null : Json.read(value, JsonNode.class);
  }

  /** 把实例元数据映射到独立字段。 */
  private CaseRecord caseRecord(CaseView cv) {
    CaseRecord r = new CaseRecord();
    r.setCaseId(cv.caseId);
    r.setAppId(cv.appId);
    r.setSceneId(cv.sceneId);
    r.setRunId(cv.runId);
    r.setStage(cv.stage);
    r.setMatchKey(cv.matchKey);
    r.setStatus(cv.status);
    r.setDeadlineAt(cv.deadlineAt);
    r.setEventSeq(cv.eventSeq);
    r.setPlanKey(planKey(cv.appId, cv.sceneId, cv.plan.planId));
    r.setPlanId(cv.plan.planId);
    r.setValidationType(cv.plan.validationType.name());
    return r;
  }
  /** 从实例元数据加载不可变方案。 */
  private CaseView caseView(CaseRecord r) {
    CaseView cv = new CaseView();
    cv.caseId = r.getCaseId();
    cv.appId = r.getAppId();
    cv.sceneId = r.getSceneId();
    cv.runId = r.getRunId();
    cv.stage = r.getStage();
    cv.matchKey = r.getMatchKey();
    cv.status = r.getStatus();
    cv.deadlineAt = r.getDeadlineAt();
    cv.eventSeq = r.getEventSeq();
    cv.archivedAt = r.getArchivedAt();
    cv.plan = plan(r.getPlanKey());
    if (cv.plan == null) throw new IllegalStateException("Missing immutable plan");
    return cv;
  }
  /** 映射历史认定元数据。 */
  private OutcomeRow outcomeRow(CaseView cv) {
    OutcomeRow r = new OutcomeRow();
    r.caseId = cv.caseId;
    r.appId = cv.appId;
    r.sceneId = cv.sceneId;
    r.runId = cv.runId;
    r.stage = cv.stage;
    r.matchKey = cv.matchKey;
    r.status = cv.status;
    r.deadlineAt = cv.deadlineAt;
    r.eventSeq = cv.eventSeq;
    r.planKey = planKey(cv.appId, cv.sceneId, cv.plan.planId);
    r.planId = cv.plan.planId;
    r.validationType = cv.plan.validationType.name();
    return r;
  }
  /** 重建历史认定头及固定方案。 */
  private CaseView outcomeView(OutcomeRow r) {
    CaseView cv = new CaseView();
    cv.caseId = r.caseId;
    cv.appId = r.appId;
    cv.sceneId = r.sceneId;
    cv.runId = r.runId;
    cv.stage = r.stage;
    cv.matchKey = r.matchKey;
    cv.status = r.status;
    cv.deadlineAt = r.deadlineAt;
    cv.eventSeq = r.eventSeq;
    cv.plan = plan(r.planKey);
    if (cv.plan == null) throw new IllegalStateException("Missing immutable plan");
    return cv;
  }
  /** 复制单侧采集数据到明确的输入、结果和依据列。 */
  private EvidenceRow evidenceRow(EvidenceEvent e) {
    EvidenceRow r = new EvidenceRow();
    r.eventId = e.eventId;
    r.appId = e.appId;
    r.sceneId = e.sceneId;
    r.planId = e.planId;
    r.runId = e.runId;
    r.stage = e.stage;
    r.matchKey = e.matchKey;
    r.side = e.side;
    r.inputJson = Json.write(e.input);
    r.resultJson = Json.write(e.result);
    r.contextJson = Json.write(e.evidence);
    r.executionError = e.executionError;
    r.observedAt = e.observedAt;
    return r;
  }
  /** 复制单侧采集数据到明确的输入、结果和依据列。 */
  private ExecutionEvidenceRow executionEvidenceRow(EvidenceEvent e) {
    ExecutionEvidenceRow r = new ExecutionEvidenceRow();
    r.eventId = e.eventId;
    r.appId = e.appId;
    r.sceneId = e.sceneId;
    r.planId = e.planId;
    r.runId = e.runId;
    r.stage = e.stage;
    r.matchKey = e.matchKey;
    r.side = e.side;
    r.inputJson = Json.write(e.input);
    r.resultJson = Json.write(e.result);
    r.contextJson = Json.write(e.evidence);
    r.executionError = e.executionError;
    r.observedAt = e.observedAt;
    return r;
  }
  /** 从采集字段还原上报协议。 */
  private EvidenceEvent event(EvidenceRow r) {
    EvidenceEvent e = new EvidenceEvent();
    e.eventId = r.eventId;
    e.appId = r.appId;
    e.sceneId = r.sceneId;
    e.planId = r.planId;
    e.runId = r.runId;
    e.stage = r.stage;
    e.matchKey = r.matchKey;
    e.side = r.side;
    e.input = node(r.inputJson);
    e.result = node(r.resultJson);
    e.evidence = node(r.contextJson);
    e.executionError = r.executionError;
    e.observedAt = r.observedAt;
    return e;
  }
  /** 拆分规则状态、原因、实际值与期望值。 */
  private CheckRow checkRow(CheckResult c) {
    CheckRow r = new CheckRow();
    r.checkId = c.checkId;
    r.status = c.status.name();
    r.reasonCode = c.reasonCode;
    r.message = c.message;
    r.expectedJson = Json.write(c.expected);
    r.actualJson = Json.write(c.actual);
    r.evidenceJson = Json.write(c.evidence);
    return r;
  }
  /** 还原逐条规则结果，不把数字转为字符串。 */
  private CheckResult checkResult(CheckRow r) {
    CheckResult c = new CheckResult();
    c.checkId = r.checkId;
    c.status = CheckStatus.valueOf(r.status);
    c.reasonCode = r.reasonCode;
    c.message = r.message;
    c.expected = node(r.expectedJson);
    c.actual = node(r.actualJson);
    c.evidence = node(r.evidenceJson);
    return c;
  }
  /** 拆分规则状态、原因、实际值与期望值。 */
  private SdkCheckRow sdkCheckRow(CheckResult c) {
    SdkCheckRow r = new SdkCheckRow();
    r.checkId = c.checkId;
    r.status = c.status.name();
    r.reasonCode = c.reasonCode;
    r.message = c.message;
    r.expectedJson = Json.write(c.expected);
    r.actualJson = Json.write(c.actual);
    r.evidenceJson = Json.write(c.evidence);
    return r;
  }
  /** 还原逐条规则结果，不把数字转为字符串。 */
  private CheckResult sdkCheckResult(SdkCheckRow r) {
    CheckResult c = new CheckResult();
    c.checkId = r.checkId;
    c.status = CheckStatus.valueOf(r.status);
    c.reasonCode = r.reasonCode;
    c.message = r.message;
    c.expected = node(r.expectedJson);
    c.actual = node(r.actualJson);
    c.evidence = node(r.evidenceJson);
    return c;
  }
  /** 映射任务身份和该时刻的报告状态。 */
  private TaskRow taskRow(TaskState s) {
    TaskRow r = new TaskRow();
    r.taskId = s.task.taskId;
    r.caseId = s.task.caseId;
    r.executorRef = s.task.executorRef;
    r.principal = s.task.principal;
    r.planDigest = s.task.planDigest;
    r.evidenceDigest = s.task.evidenceDigest;
    r.deadlineAt = s.task.deadlineAt;
    r.status = s.status;
    r.reportDigest = s.reportDigest;
    r.costMs = s.report == null ? 0 : s.report.costMs;
    return r;
  }
  /** 映射任务身份和该时刻的报告状态。 */
  private OutcomeTaskRow outcomeTaskRow(TaskState s) {
    OutcomeTaskRow r = new OutcomeTaskRow();
    r.taskId = s.task.taskId;
    r.caseId = s.task.caseId;
    r.executorRef = s.task.executorRef;
    r.principal = s.task.principal;
    r.planDigest = s.task.planDigest;
    r.evidenceDigest = s.task.evidenceDigest;
    r.deadlineAt = s.task.deadlineAt;
    r.status = s.status;
    r.reportDigest = s.reportDigest;
    r.costMs = s.report == null ? 0 : s.report.costMs;
    return r;
  }
  /** 使用历史任务状态装配报告，未完成历史不会读取后续报告。 */
  private TaskRow taskFromOutcome(OutcomeTaskRow r) {
    TaskRow t = new TaskRow();
    t.taskId = r.taskId;
    t.caseId = r.caseId;
    t.executorRef = r.executorRef;
    t.principal = r.principal;
    t.planDigest = r.planDigest;
    t.evidenceDigest = r.evidenceDigest;
    t.deadlineAt = r.deadlineAt;
    t.status = r.status;
    t.reportDigest = r.reportDigest;
    t.costMs = r.costMs;
    return t;
  }
}
