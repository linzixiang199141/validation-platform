package io.reconcile.server.service;

import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.model.WorkOperationsModels.*;
import io.reconcile.api.support.Json;
import io.reconcile.server.schedule.ScheduledWork;
import io.reconcile.store.Database;
import io.reconcile.store.entity.StorageRows.TaskRow;
import io.reconcile.store.mapper.PlatformSqlMapper;
import io.reconcile.store.mapper.WorkOperationsMapper;
import java.util.*;
import java.util.function.LongSupplier;
import org.springframework.beans.factory.annotation.Qualifier;

/** 管理员人工恢复平台内部失败工作；租户路由沿用可信上下文，SDK无新增本地表。 */
public final class WorkOperationsService {
  /** 允许人工操作的平台队列白名单，远程worker内部队列不混入。 */
  private static final Set<String> QUEUES =
      new HashSet<>(Arrays.asList("DISPATCH", "DEADLINE", "ROCKETMQ_OUTBOUND", "NOTIFICATION"));
  /** 当前租户数据库访问入口。 */
  private final Database db;
  /** 可测试的服务端时钟，不能由HTTP请求指定。 */
  private final LongSupplier clock;
  /** Spring装配使用真实时钟。 */
  @org.springframework.beans.factory.annotation.Autowired
  public WorkOperationsService(@Qualifier("platformDatabase") Database db) {
    this(db, System::currentTimeMillis);
  }
  /** 测试装配固定时钟，所有写入仍使用数据库事务。 */
  public WorkOperationsService(Database db, LongSupplier clock) {
    this.db = db;
    this.clock = clock;
  }
  /** 仅管理员可读取平台内部工作，不向普通上报身份暴露其它应用任务。 */
  private static void authorize(String principal) {
    if (!"admin".equals(principal)) throw new ProtocolException(403, "需要当前租户管理员权限");
  }
  /** 参数错误统一返回422。 */
  private static void require(boolean value, String message) {
    if (!value) throw new ProtocolException(422, message);
  }
  /** 校验有界工作键，不将路径或任意SQL片段用于动态资源访问。 */
  private static void workId(String id) {
    require(id != null && !id.trim().isEmpty() && id.length() <= 128, "工作标识无效");
  }
  /** 列表不读取原消息内容，不为每行执行任务关联查询。 */
  public Page list(String principal, Query incoming) {
    authorize(principal);
    require(incoming != null, "查询不能为空");
    Query q = Json.copy(incoming, Query.class);
    require(QUEUES.contains(q.queue), "请选择平台队列");
    require(Arrays.asList("DEAD", "PENDING", "DONE").contains(q.state), "工作状态无效");
    require(
        q.fromAt >= 0 && q.toAt > q.fromAt && q.toAt - q.fromAt <= 31L * 86400000, "执行时间范围最多31天");
    require(q.limit >= 1 && q.limit <= 100, "每页1至100条");
    require((q.afterAt == null) == (q.afterId == null), "分页游标必须完整");
    if (q.afterAt != null) {
      workId(q.afterId);
      require(q.afterAt >= q.fromAt && q.afterAt < q.toAt, "分页时间超出查询范围");
    }
    return db.read(
        c -> {
          List<Work> rows = db.mapper(WorkOperationsMapper.class).list(q, q.limit + 1);
          Page page = new Page();
          boolean more = rows.size() > q.limit;
          page.rows.addAll(rows.subList(0, Math.min(rows.size(), q.limit)));
          page.rows.forEach(
              w -> {
                w.revision = revision(w);
                w.retryBlockedReason = "请打开详情复核可补投状态";
              });
          if (more) {
            Work last = page.rows.get(page.rows.size() - 1);
            page.afterAt = last.availableAt;
            page.afterId = last.workId;
          }
          return page;
        });
  }
  /** 返回工作状态与最近审计，始终隐藏消息载荷和凭据。 */
  public Detail detail(String principal, String id) {
    authorize(principal);
    workId(id);
    return db.read(
        c -> {
          WorkOperationsMapper m = db.mapper(WorkOperationsMapper.class);
          Work w = m.get(id);
          if (w == null) throw new ProtocolException(404, "任务不存在");
          w.revision = revision(w);
          inspect(w, m);
          Detail d = new Detail();
          d.work = w;
          HistoryQuery q = new HistoryQuery();
          q.workId = id;
          d.history = m.history(q);
          return d;
        });
  }
  /** 审计查询独立分页，历史不因补投后重置尝试次数而丢失。 */
  public List<Audit> history(String principal, HistoryQuery q) {
    authorize(principal);
    require(q != null, "查询不能为空");
    workId(q.workId);
    require((q.beforeAt == null) == (q.beforeRequestId == null), "审计游标必须完整");
    if (q.beforeAt != null) {
      require(q.beforeAt >= 0, "审计时间无效");
      commandId(q.beforeRequestId);
    }
    return db.read(c -> db.mapper(WorkOperationsMapper.class).history(q));
  }
  /** 检查命令ID格式，防止超长审计键。 */
  private static void commandId(String id) {
    require(id != null && id.matches("[A-Za-z0-9_-]{16,64}"), "命令ID必须为16至64位字母数字或横线");
  }
  /** 同一命令重复请求返回原审计；行锁、摘要和当前状态同时防止重复补投。 */
  public Audit retry(String principal, Retry incoming) {
    authorize(principal);
    require(incoming != null, "补投命令不能为空");
    Retry q = Json.copy(incoming, Retry.class);
    workId(q.workId);
    commandId(q.requestId);
    require(
        q.reason != null && !q.reason.trim().isEmpty() && q.reason.length() <= 500,
        "请填写最多500字的补投原因");
    require(q.expectedRevision != null && q.expectedRevision.matches("[a-f0-9]{64}"), "请先读取任务详情");
    String digest = Json.digest(Arrays.asList(principal, q));
    return db.tx(
        c -> {
          WorkOperationsMapper m = db.mapper(WorkOperationsMapper.class);
          Work w = m.lock(q.workId);
          if (w == null) throw new ProtocolException(404, "任务不存在");
          Audit old = m.audit(q.requestId);
          if (old != null) {
            if (!digest.equals(m.commandDigest(q.requestId)))
              throw new ProtocolException(409, "相同命令ID不能修改补投内容");
            return old;
          }
          if (!revision(w).equals(q.expectedRevision))
            throw new ProtocolException(409, "任务已变化，请刷新详情");
          inspect(w, m);
          if (!w.retryable) throw new ProtocolException(409, w.retryBlockedReason);
          Audit a = new Audit();
          a.requestId = q.requestId;
          a.workId = w.workId;
          a.operator = principal;
          a.reason = q.reason;
          a.beforeState = w.state;
          a.beforeAttempts = w.attempts;
          a.lastError = w.lastError;
          a.createdAt = clock.getAsLong();
          if (m.restart(w.workId, a.createdAt, a.createdAt) != 1)
            throw new ProtocolException(409, "任务状态或租约已变化");
          m.insertAudit(a, digest);
          return a;
        });
  }
  /** 只允许失败且未持有租约的原任务恢复；已终结的规则执行要求新建重验实例。 */
  private void inspect(Work w, WorkOperationsMapper m) {
    String reason = null;
    String task = w.taskId;
    if (!QUEUES.contains(w.queue)) reason = "此队列不支持人工补投";
    else if (!"DEAD".equals(w.state)) reason = "仅死信任务可以人工补投；等待重试的任务由后台继续处理";
    else if (w.leaseUntil > clock.getAsLong()) reason = "任务仍被工作线程持有";
    else {
      boolean dispatch = "DISPATCH".equals(w.queue);
      if ("NOTIFICATION".equals(w.queue)) {
        io.reconcile.api.model.NotificationModels.Delivery d =
            db.mapper(io.reconcile.store.mapper.NotificationMapper.class).delivery(w.taskId);
        if (d == null || d.deliveredAt != null || !w.workId.equals("notify:" + d.deliveryId))
          reason = "通知批次不存在或已经确认";
      }
      if ("ROCKETMQ_OUTBOUND".equals(w.queue)) {
        try {
          ScheduledWork event = Json.read(m.payload(w.workId), ScheduledWork.class);
          event.validate();
          if (!w.workId.equals(event.eventId)) throw new IllegalArgumentException("identity");
          dispatch = event.kind == ScheduledWork.Kind.DISPATCH;
          task = event.taskId;
          w.caseId = event.caseId;
          w.taskId = task;
        } catch (RuntimeException bad) {
          reason = "原调度消息无效，禁止编辑后重投";
        }
      }
      if (reason == null && dispatch) {
        TaskRow t = db.mapper(PlatformSqlMapper.class).task(task);
        if (t == null
            || t.reportDigest != null
            || !"WAIT".equals(t.status)
            || t.deadlineAt <= clock.getAsLong()) reason = "原比对任务已完成、超时或不存在，请创建新的重验实例";
      }
    }
    w.retryBlockedReason = reason;
    w.retryable = reason == null;
  }
  /** 不返回租约凭据；变更领取次数、状态或计划时间都会使旧页面失效。 */
  private static String revision(Work w) {
    return Json.digest(
        Arrays.asList(
            w.workId, w.queue, w.state, w.availableAt, w.leaseUntil, w.attempts, w.lastError));
  }
}
