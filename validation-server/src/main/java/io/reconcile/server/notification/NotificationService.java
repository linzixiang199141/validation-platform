package io.reconcile.server.notification;

import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.model.Models.CaseView;
import io.reconcile.api.model.NotificationModels.*;
import io.reconcile.api.support.Json;
import io.reconcile.store.Database;
import io.reconcile.store.mapper.NotificationMapper;
import io.reconcile.store.queue.DurableQueue;
import java.sql.Connection;
import java.util.*;
import java.util.function.LongSupplier;

/** 订阅管理、同事务事件登记和投递查询；此服务永远不执行渠道网络调用。 */
public final class NotificationService {
  /** 持久队列名，与比对执行队列隔离。 */
  public static final String QUEUE = "NOTIFICATION";
  /** 平台或可信租户路由数据库。 */
  private final Database db;
  /** 部署固定的渠道注册表。 */
  private final NotificationRegistry registry;
  /** 服务端时钟。 */
  private final LongSupplier clock;
  /** 可选租户应用归属检查。 */
  private io.reconcile.server.tenant.TenantRegistry tenants;
  /** 创建独立服务，测试时注入固定时钟。 */
  public NotificationService(Database db, NotificationRegistry registry, LongSupplier clock) {
    this.db = db;
    this.registry = registry;
    this.clock = clock;
  }
  /** 容器可装配租户校验；普通Java装配自行提供相同可信身份边界。 */
  @org.springframework.beans.factory.annotation.Autowired(required = false)
  public void setTenants(io.reconcile.server.tenant.TenantRegistry t) {
    tenants = t;
  }
  /** 当前租户的安全渠道目录。 */
  public Catalog catalog(String principal) {
    authorizePrincipal(principal);
    return registry.catalog();
  }
  /** 参数校验转为可读422协议错误。 */
  private static void require(boolean ok, String text) {
    if (!ok) throw new ProtocolException(422, text);
  }
  /** 校验有界标识，禁止空字符串和SQL片段。 */
  private static void id(String s, int max) {
    require(s != null && s.matches("[A-Za-z0-9_.:-]{1," + max + "}"), "标识格式无效");
  }
  /** 禁止未认证调用服务。 */
  private static void authorizePrincipal(String p) {
    if (p == null || p.isEmpty()) throw new ProtocolException(403, "需要认证身份");
  }
  /** 仅归属应用和租户管理员可读取业务通知；采集来源不会自动获得整场景权限。 */
  private void authorize(String p, String app) {
    authorizePrincipal(p);
    id(app, 128);
    if (!"admin".equals(p) && !app.equals(p)) throw new ProtocolException(403, "需要应用所有者权限");
    if (tenants != null) tenants.verifyApp(io.reconcile.api.security.TenantContext.required(), app);
  }
  /** 读取场景订阅。 */
  public List<Subscription> subscriptions(String p, String app, String scene) {
    authorize(p, app);
    id(scene, 128);
    return db.read(c -> db.mapper(NotificationMapper.class).subscriptions(app, scene));
  }
  /** 保存订阅并校验乐观锁；网络重试携带相同内容和旧序号时返回已提交结果。 */
  public Subscription save(String p, Subscription incoming) {
    if (!"admin".equals(p)) throw new ProtocolException(403, "需要管理员权限");
    require(incoming != null, "订阅不能为空");
    Subscription s = Json.copy(incoming, Subscription.class);
    authorize(p, s.appId);
    id(s.sceneId, 128);
    id(s.subscriptionId, 64);
    id(s.channelRef, 64);
    require(s.title != null && !s.title.trim().isEmpty() && s.title.length() <= 128, "名称为1至128字");
    require(s.windowMs >= 1000 && s.windowMs <= 3600000 && s.revision >= 0, "合并窗口为1秒至1小时，序号不能为负");
    require(s.eventTypes != null && !s.eventTypes.isEmpty(), "至少选择一种事件");
    Set<String> events = new TreeSet<>(Arrays.asList(s.eventTypes.split(",", -1)));
    require(NotificationRegistry.EVENTS.containsAll(events), "事件类型无效");
    s.eventTypes = String.join(",", events);
    try {
      s.targetDigest = registry.digest(s.channelRef);
    } catch (IllegalArgumentException e) {
      throw new ProtocolException(422, "当前租户未配置该通知渠道");
    }
    return db.tx(
        c -> {
          NotificationMapper m = db.mapper(NotificationMapper.class);
          Subscription old = m.lockSubscription(s.subscriptionId);
          if (old != null) {
            require(old.appId.equals(s.appId) && old.sceneId.equals(s.sceneId), "订阅不能迁移应用或场景");
            if (old.revision != s.revision) {
              if (old.revision == s.revision + 1 && same(old, s)) return old;
              throw new ProtocolException(409, "订阅已被修改，请重新读取");
            }
          } else if (s.revision != 0) throw new ProtocolException(409, "订阅不存在，请重新读取");
          Subscription saved = Json.copy(s, Subscription.class);
          saved.revision = s.revision + 1;
          saved.updatedBy = p;
          saved.updatedAt = clock.getAsLong();
          if (old == null) m.insertSubscription(saved);
          else m.updateSubscription(saved);
          return saved;
        });
  }
  /** 比较用户可编辑配置及固定目标，不将时间戳当成内容。 */
  private static boolean same(Subscription a, Subscription b) {
    return Objects.equals(a.title, b.title)
        && Objects.equals(a.channelRef, b.channelRef)
        && Objects.equals(a.targetDigest, b.targetDigest)
        && Objects.equals(a.eventTypes, b.eventTypes)
        && a.windowMs == b.windowMs
        && a.enabled == b.enabled;
  }
  /** 必须在结果/处理事务中调用；关闭时不访问新增通知表。异常传播保证结果和通知共同提交或回滚。 */
  public void record(
      Connection c, CaseView cv, String type, String resolution, String sourceKey, long at) {
    if (!registry.enabled()) return;
    if (!org.springframework.transaction.support.TransactionSynchronizationManager
        .isActualTransactionActive())
      throw new IllegalStateException("Notification registration requires existing transaction");
    NotificationMapper m = db.mapper(NotificationMapper.class);
    for (Subscription s : m.subscriptions(cv.appId, cv.sceneId)) {
      if (!s.enabled || !Arrays.asList(s.eventTypes.split(",")).contains(type)) continue;
      Event e = new Event();
      e.eventId = Json.digest(Arrays.asList(s.subscriptionId, s.revision, cv.caseId, sourceKey));
      if (m.event(e.eventId) != null) continue;
      long end = Math.multiplyExact(Math.floorDiv(at, s.windowMs) + 1, s.windowMs);
      String did = Json.digest(Arrays.asList(s.subscriptionId, s.revision, type, resolution, end));
      Delivery d = m.lockDelivery(did);
      // 旧窗口已经封存（时间漂移或慢事务）时，源事件独立成批；不修改已发送的摘要。
      if (d != null && d.sealed) {
        did = Json.digest(Arrays.asList(did, e.eventId));
        d = m.lockDelivery(did);
      }
      if (d == null) {
        d = new Delivery();
        d.deliveryId = did;
        d.subscriptionId = s.subscriptionId;
        d.subscriptionRevision = s.revision;
        d.appId = s.appId;
        d.sceneId = s.sceneId;
        d.channelRef = s.channelRef;
        d.targetDigest = s.targetDigest;
        d.eventType = type;
        d.resolution = resolution;
        d.windowEnd = end;
        d.firstAt = at;
        d.lastAt = at;
        d.createdAt = at;
        m.insertDelivery(d);
        new DurableQueue(db).enqueueReference(c, QUEUE, "notify:" + did, null, did, end);
      }
      e.deliveryId = did;
      e.caseId = cv.caseId;
      e.eventSeq = cv.eventSeq;
      e.sourceKey = sourceKey;
      e.status = cv.status;
      e.resolution = resolution;
      e.occurredAt = at;
      m.insertEvent(e);
      if (m.append(did, at) != 1)
        throw new IllegalStateException("Sealed notification cannot accept new events");
    }
  }
  /** 有界游标查询，不执行全量COUNT。 */
  public Page list(String p, Query incoming) {
    require(incoming != null, "查询不能为空");
    Query q = Json.copy(incoming, Query.class);
    authorize(p, q.appId);
    id(q.sceneId, 128);
    require(q.fromAt >= 0 && q.toAt > q.fromAt && q.toAt - q.fromAt <= 31L * 86400000, "时间范围最多31天");
    require(q.state == null || Arrays.asList("PENDING", "DONE", "DEAD").contains(q.state), "状态无效");
    require((q.beforeAt == null) == (q.beforeId == null), "游标必须完整");
    if (q.beforeAt != null) {
      id(q.beforeId, 64);
      require(q.beforeAt >= q.fromAt && q.beforeAt < q.toAt, "游标时间超出范围");
    }
    return db.read(
        c -> {
          List<Delivery> rows = db.mapper(NotificationMapper.class).list(q);
          Page page = new Page();
          page.rows.addAll(rows.subList(0, Math.min(50, rows.size())));
          if (rows.size() > 50) {
            Delivery last = page.rows.get(49);
            page.beforeAt = last.createdAt;
            page.beforeId = last.deliveryId;
          }
          return page;
        });
  }
  /** 详情鉴权后读取事件定位；查询不会返回业务原始证据。 */
  public Detail detail(String p, DetailQuery q) {
    require(q != null, "查询不能为空");
    id(q.deliveryId, 64);
    if (q.afterEventId != null) id(q.afterEventId, 64);
    return db.read(
        c -> {
          NotificationMapper m = db.mapper(NotificationMapper.class);
          Delivery d = m.delivery(q.deliveryId);
          if (d == null) throw new ProtocolException(404, "通知不存在");
          authorize(p, d.appId);
          Detail detail = new Detail();
          detail.delivery = d;
          List<Event> events = m.events(q.deliveryId, q.afterEventId, 51);
          detail.events.addAll(events.subList(0, Math.min(50, events.size())));
          if (events.size() > 50) detail.afterEventId = detail.events.get(49).eventId;
          return detail;
        });
  }
}
