package io.reconcile.store.mapper;

import io.reconcile.store.archive.ArchivePointer;
import io.reconcile.store.entity.CaseRecord;
import io.reconcile.store.entity.StorageRows.TaskRow;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/** 生命周期专用SQL；按状态时间索引游标、小批候选和实例主键操作，禁止无界全表清理。 */
public interface LifecycleMapper {
  /** 按指定终态的保留截止时间翻页；不可处理候选也推进游标，避免头部长期阻塞。 */
  List<CaseRecord> candidates(
      @Param("status") String status,
      @Param("before") long before,
      @Param("afterAt") long afterAt,
      @Param("afterId") String afterId,
      @Param("limit") int limit);
  /** 估算证据/报告字符串UTF-8上界；超大实例跳过归档并发出指标，不一次装入整库。 */
  long payloadCharacters(@Param("caseId") String caseId);
  /** 是否存在仍在等待报告的任务，TIMEOUT仅在异常处理关闭后才能归档。 */
  boolean waitingTasks(@Param("caseId") String caseId);
  /** 尚有租约、死信或待发通知批次时不能清理；通知通过event/delivery关联。普通终态调度可原子终止。 */
  boolean blockingWork(@Param("caseId") String caseId, @Param("now") long now);
  /** 兼容旧消息没有case_id的情况，精确用确定的work_id检查，不解析全队列。 */
  boolean blockingLegacyWork(@Param("ids") List<String> ids, @Param("now") long now);
  /** 持有实例锁、复验快照并确认没有有效租约后，停止该实例剩余的派发/到期调度。 */
  int retireWork(
      @Param("caseId") String caseId, @Param("ids") List<String> ids, @Param("now") long now);
  /** 提交归档指针；与下方大字段清空保持同一数据库事务。 */
  int archive(
      @Param("caseId") String caseId, @Param("p") ArchivePointer pointer, @Param("now") long now);
  /** 只清空证据大字段；侧、时间、认证身份等元数据继续支持索引及历史引用。 */
  int clearEvidence(@Param("caseId") String caseId);
  /** 只清空报告大字段；状态、reason_code和rule_id保留，现有看板统计不改变。 */
  int clearChecks(@Param("caseId") String caseId);
  /** RocketMQ补偿：只查超出缓冲仍WAIT的实例，按deadline索引游标推进。 */
  List<CaseRecord> overdueCases(
      @Param("before") long before,
      @Param("afterAt") long afterAt,
      @Param("afterId") String afterId,
      @Param("limit") int limit);
  /** 任务超时补偿使用独立status/deadline索引，不读取采集JSON。 */
  List<TaskRow> overdueTasks(
      @Param("before") long before,
      @Param("afterAt") long afterAt,
      @Param("afterId") String afterId,
      @Param("limit") int limit);
}
