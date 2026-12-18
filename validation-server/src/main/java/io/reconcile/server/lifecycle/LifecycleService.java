package io.reconcile.server.lifecycle;

import static io.reconcile.server.monitoring.PlatformMetrics.WorkEvent.*;

import io.reconcile.api.support.Json;
import io.reconcile.server.monitoring.PlatformMetrics;
import io.reconcile.store.*;
import io.reconcile.store.archive.*;
import io.reconcile.store.entity.*;
import io.reconcile.store.entity.StorageRows.*;
import io.reconcile.store.mapper.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** 有界冷热迁移：快照、外部持久写/校验、锁内复核与清空；任何失败均保留在线数据。 */
public final class LifecycleService {
  /** 固定租户数据库。 */
  private final Database db;
  /** 已验证的部署策略。 */
  private final LifecycleProperties policy;
  /** 平台统一指标，不以实例ID打标签。 */
  private final PlatformMetrics metrics;
  /** 每次只轮转处理一种终态，限制SQL及内存峰值。 */
  private final String[] statuses = {
    "MATCH", "PASS", "OBSERVED", "DIFF", "ERROR", "UNCOMPARABLE", "MISSING"
  };
  /** 每种终态当前扫描位置；内存游标丢失仅重复候选，归档标记保证不会再次清空。 */
  private final Map<String, Cursor> cursors = new HashMap<>();
  /** 下一轮处理的终态序号。 */
  private int statusIndex;
  /** 索引游标，不使用OFFSET。 */
  private static final class Cursor {
    /** 已考察的最后更新时间。 */
    long time;
    /** 同时间内最后实例编号。 */
    String id = "";
  }
  /** 绑定固定租户和冷存储；读写方法通过同一Database保证租户边界。 */
  public LifecycleService(Database db, LifecycleProperties policy, PlatformMetrics metrics) {
    policy.validate();
    this.db = db;
    this.policy = policy;
    this.metrics = metrics;
  }
  /** 读取一批符合保留时间的候选，跳过阻塞项，外部IO绝不放进可重试的写事务。 */
  public synchronized int runOnce(long now) {
    if (!policy.getEnabled()) return 0;
    String status = statuses[statusIndex];
    statusIndex = (statusIndex + 1) % statuses.length;
    long retention = retention(status);
    if (retention == 0) return 0;
    long before = now - retention;
    Cursor cursor = cursors.computeIfAbsent(status, k -> new Cursor());
    List<CaseRecord> rows =
        db.read(
            c ->
                mapper().candidates(status, before, cursor.time, cursor.id, policy.getBatchSize()));
    if (rows.isEmpty()) {
      cursor.time = 0;
      cursor.id = "";
      return 0;
    }
    List<ArchivePayload> payloads = new ArrayList<>();
    List<byte[]> bytes = new ArrayList<>();
    long total = 0;
    for (CaseRecord row : rows) {
      if (Thread.currentThread().isInterrupted()) break;
      ArchivePayload payload = db.read(c -> snapshot(row.getCaseId(), before, now));
      if (payload != null) {
        byte[] data = Json.write(payload).getBytes(StandardCharsets.UTF_8);
        if (data.length > policy.getMaxEntryBytes()) {
          metrics.work(ARCHIVE_OVERSIZE);
        } else {
          if (!bytes.isEmpty() && total + data.length + 1 > policy.getMaxBatchBytes()) break;
          total += data.length + 1;
          payloads.add(payload);
          bytes.add(data);
        }
      }
      cursor.time = row.getUpdatedAt();
      cursor.id = row.getCaseId();
    }
    if (bytes.isEmpty()) return 0;
    try {
      List<ArchivePointer> addresses = db.archiveStorage().writeBatch(db.archiveNamespace(), bytes);
      if (addresses.size() != bytes.size())
        throw new IllegalStateException("Archive batch count mismatch");
      // 全批先回读校验；适配器返回成功不等于对象内容与期望一致。
      for (int i = 0; i < bytes.size(); i++) {
        ArchivePointer address = addresses.get(i);
        if (address == null
            || address.length != bytes.get(i).length
            || !FileArchiveStorage.sha256(bytes.get(i)).equals(address.digest)
            || !Arrays.equals(
                bytes.get(i), db.archiveStorage().read(db.archiveNamespace(), address)))
          throw new IllegalStateException("Archive verification mismatch");
      }
      int committed = 0;
      for (int i = 0; i < payloads.size(); i++) {
        final int at = i;
        boolean done =
            db.tx(
                c -> {
                  ArchivePayload original = payloads.get(at);
                  CaseRecord locked = db.mapper(CaseMapper.class).lockById(original.caseId);
                  if (locked == null || locked.getArchivedAt() != 0) return false;
                  ArchivePayload current = snapshot(original.caseId, before, now);
                  if (current == null || !Json.digest(current).equals(Json.digest(original)))
                    return false;
                  List<String> ids = workIds(original.caseId);
                  mapper().retireWork(original.caseId, ids, now);
                  // retireWork持有相应工作行锁；并发领取已获租约或新出现死信时本次退出，不能清空。
                  if (mapper().blockingWork(original.caseId, now)
                      || mapper().blockingLegacyWork(ids, now))
                    throw new IllegalStateException("Work changed while archiving");
                  if (mapper().archive(original.caseId, addresses.get(at), now) != 1)
                    throw new IllegalStateException("Archive race");
                  mapper().clearEvidence(original.caseId);
                  mapper().clearChecks(original.caseId);
                  return true;
                });
        if (done) {
          committed++;
          metrics.work(ARCHIVE_OK);
        } else metrics.work(ARCHIVE_SKIPPED);
      }
      return committed;
    } catch (RuntimeException e) {
      metrics.work(ARCHIVE_ERROR);
      throw e;
    }
  }
  /** 不同终态使用不同保留期，OPEN异常永远不会仅因时间经过而归档。 */
  private long retention(String status) {
    if (Arrays.asList("MATCH", "PASS", "OBSERVED").contains(status))
      return policy.getSuccessRetentionMs();
    return "MISSING".equals(status)
        ? policy.getMissingRetentionMs()
        : policy.getResolvedRetentionMs();
  }
  /** 在一致性读或实例锁内二次验证终态、处理状态、待执行任务、消息租约与容量。 */
  private ArchivePayload snapshot(String id, long before, long now) {
    CaseRecord row = db.mapper(CaseMapper.class).selectById(id);
    if (row == null
        || row.getArchivedAt() != 0
        || "WAIT".equals(row.getStatus())
        || retention(row.getStatus()) == 0
        || row.getUpdatedAt() > now - retention(row.getStatus())
        || mapper().waitingTasks(id)) return null;
    PlatformSqlMapper sql = db.mapper(PlatformSqlMapper.class);
    FindingRow finding = sql.finding(id);
    boolean success = Arrays.asList("MATCH", "PASS", "OBSERVED").contains(row.getStatus());
    if ((!success && finding == null)
        || (finding != null
            && ("OPEN".equals(finding.resolution)
                || finding.updatedAt > now - retention(row.getStatus())))) return null;
    if (mapper().blockingWork(id, now) || mapper().blockingLegacyWork(workIds(id), now))
      return null;
    // JSON字符串再序列化会产生转义，6字节/字符保守预估；完整长度还会在序列化后检查。
    if (mapper().payloadCharacters(id) > policy.getMaxEntryBytes() / 6) {
      metrics.work(ARCHIVE_OVERSIZE);
      return null;
    }
    ArchivePayload p = new ArchivePayload();
    p.namespace = db.archiveNamespace();
    p.caseId = id;
    p.evidence = sql.evidence(id);
    for (TaskRow task : sql.tasks(id)) p.checks.addAll(sql.checks(task.taskId));
    return p;
  }
  /** 用确定消息键兼容历史无case_id消息；新消息直接使用case_id索引。 */
  private List<String> workIds(String id) {
    List<String> ids = new ArrayList<>();
    ids.add("case-deadline:" + id);
    for (TaskRow task : db.mapper(PlatformSqlMapper.class).tasks(id)) {
      ids.add("task-deadline:" + task.taskId);
      ids.add("dispatch:" + task.taskId);
    }
    return ids;
  }
  /** 获取固定数据库的类型化Mapper。 */
  private LifecycleMapper mapper() {
    return db.mapper(LifecycleMapper.class);
  }
}
