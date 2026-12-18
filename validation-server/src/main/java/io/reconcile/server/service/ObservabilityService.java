package io.reconcile.server.service;

import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.model.ObservabilityModels.*;
import io.reconcile.api.support.Json;
import io.reconcile.server.monitoring.PlatformMetrics.Operation;
import io.reconcile.store.Database;
import io.reconcile.store.mapper.ObservabilityMapper;
import io.reconcile.store.repository.RelationalStore;
import java.util.*;
import java.util.concurrent.Semaphore;
import org.springframework.beans.factory.annotation.Qualifier;

/** 在线结果查询与分析。只使用现有事实表，不改变执行链路，不创建客户端消息表。 */
public final class ObservabilityService {
  /** 单次统计实例上限，超限要求缩小时间窗；TODO OBS-01 用异步聚合替代大流量在线扫描。 */
  public static final int MAX_CASES = 5000;
  /** 异常规则投影上限，防止一个场景规则过多挤占内存。 */
  public static final int MAX_FAILURES = 20000;
  /** 最长在线时间跨度，单位毫秒。 */
  private static final long MAX_WINDOW = 7L * 24 * 60 * 60 * 1000;
  /** 只读事务和 Mapper 所属数据源。 */
  private final Database db;
  /** 复用现有实例读取授权。 */
  private final ValidationService service;
  /** 每服务进程最多同时处理两次统计；TODO OBS-02 加入租户配额和聚合查询路由。 */
  private final Semaphore analysisSlots = new Semaphore(2);

  /** 构造只读服务；普通 Spring MVC 可显式导入此类和控制器。 */
  public ObservabilityService(
      @Qualifier("platformDatabase") Database db, ValidationService service) {
    this.db = db;
    this.service = service;
  }

  /** 查询有权限的一页实例；按二元游标翻页，避免 OFFSET 和额外 COUNT。 */
  public Page list(String principal, Query input) {
    return service
        .operationalMetrics()
        .measure(Operation.RESULT_LIST, () -> listInternal(principal, input));
  }

  /** 保留原始业务与事务边界，由外层统一记录运行指标。 */
  private Page listInternal(String principal, Query input) {
    Query q = validate(principal, input);
    return db.read(
        c -> {
          List<CaseRow> rows =
              db.mapper(ObservabilityMapper.class).cases(principal, q, q.limit + 1);
          Page page = new Page();
          boolean more = rows.size() > q.limit;
          page.rows.addAll(rows.subList(0, Math.min(q.limit, rows.size())));
          if (more) {
            CaseRow last = page.rows.get(page.rows.size() - 1);
            page.beforeCreatedAt = last.createdAt;
            page.beforeCaseId = last.caseId;
          }
          return page;
        });
  }

  /** 同一只读事务中加载各侧数据、实际/预期结果、处理历史和权限。 */
  public Detail detail(String principal, String caseId) {
    return service
        .operationalMetrics()
        .measure(Operation.RESULT_DETAIL, () -> detailInternal(principal, caseId));
  }

  /** 保留原始业务与事务边界，由外层统一记录运行指标。 */
  private Detail detailInternal(String principal, String caseId) {
    require(principal != null && !principal.trim().isEmpty(), "缺少认证主体");
    require(caseId != null && caseId.matches("[a-f0-9]{64}"), "实例标识格式错误");
    return db.read(
        c -> {
          RelationalStore store = new RelationalStore(db);
          CaseView cv = store.loadCase(caseId, false);
          if (cv == null) throw new ProtocolException(404, "实例不存在");
          service.authorizeRead(principal, cv);
          Detail detail = new Detail();
          detail.instance = cv;
          detail.summary = db.mapper(ObservabilityMapper.class).summary(caseId);
          detail.finding = store.finding(caseId);
          detail.canHandle = "admin".equals(principal) || principal.equals(cv.appId);
          return detail;
        });
  }

  /** 对同一授权集合计算精确统计，容量超限不返回截断统计，不读取证据大字段。 */
  public Overview overview(String principal, Query input) {
    return service
        .operationalMetrics()
        .measure(Operation.RESULT_ANALYSIS, () -> overviewInternal(principal, input));
  }

  /** 保留原始业务与事务边界，由外层统一记录运行指标。 */
  private Overview overviewInternal(String principal, Query input) {
    Query q = validate(principal, input);
    q.beforeCreatedAt = null;
    q.beforeCaseId = null;
    if (!analysisSlots.tryAcquire()) throw new ProtocolException(429, "分析查询繁忙，请稍后重试");
    try {
      return db.read(
          c -> {
            ObservabilityMapper mapper = db.mapper(ObservabilityMapper.class);
            List<CaseRow> rows = mapper.cases(principal, q, MAX_CASES + 1);
            if (rows.size() > MAX_CASES)
              throw new ProtocolException(422, "时间窗内实例超过 5000 条，请缩小时间范围或增加筛选条件");
            Overview o = new Overview();
            o.generatedAt = System.currentTimeMillis();
            o.fromAt = q.fromAt;
            o.toAt = q.toAt;
            o.total = rows.size();
            long width = Math.max(1, (q.toAt - q.fromAt + 23) / 24);
            for (long start = q.fromAt; start < q.toAt; start += width) {
              Bucket b = new Bucket();
              b.fromAt = start;
              b.toAt = Math.min(q.toAt, start + width);
              o.buckets.add(b);
            }
            List<String> ids = new ArrayList<>();
            for (CaseRow r : rows) {
              ids.add(r.caseId);
              increment(o.statuses, r.status);
              increment(o.validationTypes, r.validationType);
              if (r.resolution != null) increment(o.resolutions, r.resolution);
              Bucket b = o.buckets.get((int) ((r.createdAt - q.fromAt) / width));
              b.total++;
              increment(b.statuses, r.status);
            }
            o.compared =
                count(o.statuses, "MATCH") + count(o.statuses, "PASS") + count(o.statuses, "DIFF");
            o.differenceRate =
                o.compared == 0 ? null : (double) count(o.statuses, "DIFF") / o.compared;
            if (!ids.isEmpty()) {
              List<FailureRow> failures = mapper.failures(ids, MAX_FAILURES + 1);
              if (failures.size() > MAX_FAILURES)
                throw new ProtocolException(422, "异常规则记录超过 20000 条，请缩小时间范围或增加筛选条件");
              Map<List<Object>, FailureGroup> groups = new LinkedHashMap<>();
              Map<List<Object>, Set<String>> cases = new HashMap<>();
              for (FailureRow f : failures) {
                if (f.reasonCode != null && f.reasonCode.trim().isEmpty()) f.reasonCode = null;
                List<Object> key =
                    Arrays.asList(f.planId, f.checkId, f.reasonCode, f.status, f.required);
                FailureGroup g = groups.get(key);
                if (g == null) {
                  g = new FailureGroup();
                  g.planId = f.planId;
                  g.checkId = f.checkId;
                  g.reasonCode = f.reasonCode;
                  g.status = f.status;
                  g.required = f.required;
                  groups.put(key, g);
                  cases.put(key, new HashSet<>());
                }
                g.checks++;
                cases.get(key).add(f.caseId);
                g.cases = cases.get(key).size();
              }
              o.failures.addAll(groups.values());
              o.failures.sort(
                  Comparator.comparingLong((FailureGroup g) -> g.cases)
                      .reversed()
                      .thenComparing(g -> g.planId)
                      .thenComparing(g -> g.checkId)
                      .thenComparing(g -> Objects.toString(g.reasonCode, ""))
                      .thenComparing(g -> g.status));
            }
            return o;
          });
    } finally {
      analysisSlots.release();
    }
  }

  /** 复制并校验所有输入，筛选值始终参数绑定；不修改调用方原始对象。 */
  private Query validate(String principal, Query input) {
    require(principal != null && !principal.trim().isEmpty(), "缺少认证主体");
    require(input != null, "查询条件不能为空");
    Query q = Json.read(Json.write(input), Query.class);
    q.appId = clean(q.appId, 128);
    q.sceneId = clean(q.sceneId, 128);
    require(q.appId != null && q.sceneId != null, "请填写应用标识和场景标识");
    require(
        q.fromAt > 0 && q.toAt > q.fromAt && q.toAt - q.fromAt <= MAX_WINDOW, "创建时间范围必须有效且不超过七天");
    require(q.limit >= 1 && q.limit <= 100, "每页条数必须为 1~100");
    q.planId = clean(q.planId, 128);
    q.stage = clean(q.stage, 128);
    q.matchKey = clean(q.matchKey, 512);
    q.status = clean(q.status, 32);
    q.resolution = clean(q.resolution, 16);
    q.checkId = clean(q.checkId, 128);
    q.reasonCode = clean(q.reasonCode, 256);
    q.checkStatus = clean(q.checkStatus, 32);
    require(!q.reasonCodeMissing || q.reasonCode == null, "原因码与未提供原因码不能同时筛选");
    require(
        q.status == null
            || Arrays.asList(
                    "WAIT", "MATCH", "PASS", "DIFF", "MISSING", "UNCOMPARABLE", "ERROR", "OBSERVED")
                .contains(q.status),
        "未知实例状态");
    require(
        q.resolution == null
            || Arrays.asList("OPEN", "EXPECTED", "FIXED", "IGNORED").contains(q.resolution),
        "未知处理状态");
    require(
        q.checkStatus == null
            || Arrays.asList("FAIL", "ERROR", "UNCOMPARABLE", "SKIP").contains(q.checkStatus),
        "未知异常规则状态");
    require((q.beforeCreatedAt == null) == (q.beforeCaseId == null), "分页游标必须完整");
    if (q.beforeCreatedAt != null)
      require(
          q.beforeCreatedAt >= q.fromAt
              && q.beforeCreatedAt < q.toAt
              && q.beforeCaseId.matches("[a-f0-9]{64}"),
          "分页游标无效");
    return q;
  }

  /** 将空白筛选转为空；超长值拒绝而不静默截断。 */
  private static String clean(String value, int max) {
    if (value == null || value.trim().isEmpty()) return null;
    require(value.length() <= max, "筛选字段过长");
    return value.trim();
  }
  /** 统一返回可呈现给前端的参数错误。 */
  private static void require(boolean ok, String message) {
    if (!ok) throw new ProtocolException(422, message);
  }
  /** 增加分组计数。 */
  private static void increment(Map<String, Long> counts, String key) {
    counts.put(key, count(counts, key) + 1);
  }
  /** 未出现的状态返回零，避免将缺项当作统计异常。 */
  private static long count(Map<String, Long> counts, String key) {
    return counts.getOrDefault(key, 0L);
  }
}
