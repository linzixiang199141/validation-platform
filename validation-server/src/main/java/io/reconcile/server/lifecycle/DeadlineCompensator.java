package io.reconcile.server.lifecycle;

import static io.reconcile.server.monitoring.PlatformMetrics.WorkEvent.*;

import io.reconcile.server.monitoring.PlatformMetrics;
import io.reconcile.server.service.ValidationService;
import io.reconcile.store.Database;
import io.reconcile.store.entity.CaseRecord;
import io.reconcile.store.entity.StorageRows.TaskRow;
import io.reconcile.store.mapper.LifecycleMapper;
import java.util.*;

/** 低频超时补偿，只检查超出缓冲仍WAIT的索引记录；独立预算，绝不全量接管MQ队列。 */
public final class DeadlineCompensator {
  /** 失败保留具体标识便于人工定位，不打印采集正文。 */
  private static final org.slf4j.Logger LOG =
      org.slf4j.LoggerFactory.getLogger(DeadlineCompensator.class);
  /** 固定租户数据库。 */
  private final Database db;
  /** 复用已有到期处理的锁和幂等语义。 */
  private final ValidationService service;
  /** 补偿开关、宽限和单轮条数。 */
  private final LifecycleProperties policy;
  /** 统一运行指标。 */
  private final PlatformMetrics metrics;
  /** 已遍历的实例截止时间。 */
  private long caseAt;
  /** 同时间内实例游标。 */
  private String caseId = "";
  /** 已遍历的任务截止时间。 */
  private long taskAt;
  /** 同时间内任务游标。 */
  private String taskId = "";
  /** 后台单线程调用，实例及任务使用独立游标；重启后允许重新检查。 */
  public DeadlineCompensator(
      Database db, ValidationService service, LifecycleProperties policy, PlatformMetrics metrics) {
    policy.validate();
    this.db = db;
    this.service = service;
    this.policy = policy;
    this.metrics = metrics;
  }
  /** 每轮最多2*batchSize次检查，失败也推进游标，下一周期再重访，不忙等重试同一条。 */
  public synchronized int runOnce(long now) {
    if (!policy.getCompensationEnabled()) return 0;
    long before = now - policy.getCompensationGraceMs();
    LifecycleMapper m = db.mapper(LifecycleMapper.class);
    List<CaseRecord> cases =
        db.read(c -> m.overdueCases(before, caseAt, caseId, policy.getCompensationBatchSize()));
    for (CaseRecord row : cases) {
      try {
        service.expireCase(row.getCaseId(), now);
        metrics.work(COMPENSATION_CHECK);
      } catch (RuntimeException e) {
        metrics.work(COMPENSATION_ERROR);
        LOG.error("Case compensation failed: {}", row.getCaseId(), e);
      }
      caseAt = row.getDeadlineAt();
      caseId = row.getCaseId();
    }
    if (cases.size() < policy.getCompensationBatchSize()) {
      caseAt = 0;
      caseId = "";
    }
    List<TaskRow> tasks =
        db.read(c -> m.overdueTasks(before, taskAt, taskId, policy.getCompensationBatchSize()));
    for (TaskRow row : tasks) {
      try {
        service.expireTask(row.taskId, now);
        metrics.work(COMPENSATION_CHECK);
      } catch (RuntimeException e) {
        metrics.work(COMPENSATION_ERROR);
        LOG.error("Task compensation failed: {}", row.taskId, e);
      }
      taskAt = row.deadlineAt;
      taskId = row.taskId;
    }
    if (tasks.size() < policy.getCompensationBatchSize()) {
      taskAt = 0;
      taskId = "";
    }
    return cases.size() + tasks.size();
  }
}
