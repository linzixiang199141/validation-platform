package io.reconcile.store.queue;

import io.reconcile.store.Database;
import io.reconcile.store.mapper.WorkMapper;
import java.sql.Connection;
import java.util.*;

/** 平台持久任务/到期索引队列；只查询待执行索引，不扫描结果主表；可替换 ROCKETMQ 到期驱动。 */
public final class DurableQueue {
  /** 一次带租约的领取结果，完成和重试必须携带同一个 token。 */
  public static class Item {
    /** 全局任务键，重复入队复用该值。 */
    public String id;
    /** 固定任务快照或实例标识。 */
    public String body;
    /** 所属实例；平台到期检查直接使用该编号。 */
    public String caseId;
    /** 所属任务；平台执行时按此编号读取不可变规则及证据。 */
    public String taskId;
    /** 本次领取的 fencing token，阻止过期执行器覆盖新持有者。 */
    public String token;
    /** 已领取次数，用于有限重试与退避。 */
    public int attempts;
  }
  /** MyBatis-Plus 事务访问入口。 */
  private final Database db;
  /** 复用平台数据库，不访问业务方数据库。 */
  public DurableQueue(Database db) {
    this.db = db;
  }
  /** 与实例/报告写入同一事务登记任务；Connection 参数仅为兼容原事务 API。 */
  public void enqueue(Connection c, String queue, String id, String body, long at) {
    WorkMapper mapper = db.mapper(WorkMapper.class);
    Item old = mapper.item(id);
    if (old != null) {
      if (!java.util.Objects.equals(old.body, body) || old.caseId != null || old.taskId != null)
        throw new IllegalArgumentException("Work ID conflict");
      return;
    }
    mapper.insertWork(id, queue, body, null, null, at, QueueClaimOptions.bucket(id));
  }
  /** 平台内部工作只保存关联编号，避免在队列里重复存放整段规则和证据。 */
  public void enqueueReference(
      Connection c, String queue, String id, String caseId, String taskId, long at) {
    WorkMapper mapper = db.mapper(WorkMapper.class);
    Item old = mapper.item(id);
    if (old != null) {
      if (!java.util.Objects.equals(old.caseId, caseId)
          || !java.util.Objects.equals(old.taskId, taskId)
          || old.body != null) throw new IllegalArgumentException("Work ID conflict");
      return;
    }
    mapper.insertWork(id, queue, null, caseId, taskId, at, QueueClaimOptions.bucket(id));
  }
  /** 平台消息同时保留实例和任务索引，归档无需解析或扫描消息正文。 */
  public void enqueueMessage(
      Connection c, String queue, String id, String body, String caseId, String taskId, long at) {
    WorkMapper mapper = db.mapper(WorkMapper.class);
    Item old = mapper.item(id);
    if (old != null) {
      if (!Objects.equals(old.body, body)
          || !Objects.equals(old.caseId, caseId)
          || !Objects.equals(old.taskId, taskId))
        throw new IllegalArgumentException("Work ID conflict");
      return;
    }
    mapper.insertWork(id, queue, body, caseId, taskId, at, QueueClaimOptions.bucket(id));
  }
  /** 从到期索引有界选取，再用条件更新竞争租约；多实例重复候选不会重复持有。 */
  public List<Item> claim(String queue, long now, int limit, long leaseMs) {
    return claim(queue, now, limit, leaseMs, QueueClaimOptions.DEFAULT);
  }
  /** 三次 SQL 完成候选读取、条件批抢及获胜者读取，不为每个任务单独往返数据库。 */
  public List<Item> claim(
      String queue, long now, int limit, long leaseMs, QueueClaimOptions options) {
    if (limit < 1
        || limit > 1000
        || leaseMs < 1
        || options == null
        || now > Long.MAX_VALUE - leaseMs)
      throw new IllegalArgumentException("Invalid claim bounds");
    return db.tx(
        c -> {
          WorkMapper m = db.mapper(WorkMapper.class);
          List<String> ids =
              m.dueBatch(
                  queue,
                  now,
                  limit,
                  options.bucketFrom,
                  options.bucketTo,
                  options.mode == QueueClaimOptions.Mode.SKIP_LOCKED);
          if (ids.isEmpty()) return Collections.emptyList();
          String token = UUID.randomUUID().toString();
          m.claimBatch(ids, now, now + leaseMs, token);
          return m.claimedBatch(ids, token);
        });
  }
  /** 启动时检测迁移列与可选数据库能力；显式 SKIP_LOCKED 不支持时直接拒绝启动。 */
  public void validate(QueueClaimOptions options) {
    db.tx(
        c -> {
          if (options.mode == QueueClaimOptions.Mode.SKIP_LOCKED) {
            String product = c.getMetaData().getDatabaseProductName();
            if (!("MySQL".equals(product) && c.getMetaData().getDatabaseMajorVersion() >= 8))
              throw new IllegalArgumentException(
                  "SKIP_LOCKED requires MySQL 8+; use OPTIMISTIC otherwise");
          }
          db.mapper(WorkMapper.class).schedulingSchema();
          db.mapper(WorkMapper.class)
              .dueBatch(
                  "DEADLINE",
                  0,
                  1,
                  options.bucketFrom,
                  options.bucketTo,
                  options.mode == QueueClaimOptions.Mode.SKIP_LOCKED);
          return null;
        });
  }
  /** 续租只作用于仍未到期的当前 token；失效执行者不能重新取得已转移的执行权。 */
  public void renew(List<Item> items, long now, long leaseMs) {
    if (items.isEmpty()) return;
    if (items.size() > 1000) throw new IllegalArgumentException("Renew batch too large");
    db.tx(c -> db.mapper(WorkMapper.class).renewBatch(items, now, now + leaseMs));
  }
  /** 小批清理成功任务；调用方明确配置保留周期后才执行，不删除故障任务与业务结果。 */
  public int purgeDone(String queue, long before, int limit, QueueClaimOptions options) {
    if (limit < 1 || limit > 1000) throw new IllegalArgumentException("Invalid cleanup limit");
    return db.tx(
        c -> {
          WorkMapper m = db.mapper(WorkMapper.class);
          List<String> ids =
              m.expiredDone(queue, before, limit, options.bucketFrom, options.bucketTo);
          return ids.isEmpty() ? 0 : m.deleteDone(ids, before);
        });
  }
  /** 只有当前租约持有者可以完成任务。 */
  public void complete(Item item) {
    db.tx(
        c -> db.mapper(WorkMapper.class).complete(item.id, item.token, System.currentTimeMillis()));
  }
  /** 释放租约并设置下一次执行时间；永久失败进入 DEAD 供告警和人工补偿。 */
  public void retry(Item item, long at, String error, boolean permanent) {
    db.tx(
        c ->
            db.mapper(WorkMapper.class)
                .retry(
                    item.id,
                    item.token,
                    at,
                    error.substring(0, Math.min(256, error.length())),
                    permanent ? "DEAD" : "PENDING"));
  }
  /** 队列状态计数用于低频运维查询；高吞吐指标应接外部监控。 */
  public long count(String state) {
    return db.tx(c -> db.mapper(WorkMapper.class).count(state));
  }
}
