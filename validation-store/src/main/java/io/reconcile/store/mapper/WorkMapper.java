package io.reconcile.store.mapper;

import io.reconcile.store.queue.DurableQueue.Item;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/** XML 实现的队列 Mapper，领取、完成、重试均带租约条件。 */
public interface WorkMapper {
  /** 空结果探测三个调度列，避免全桶模式启动后才发现清理或入队字段尚未迁移。 */
  List<java.util.Map<String, Object>> schedulingSchema();
  /** 按工作键读取固定内容，用于幂等入队。 */
  String body(@Param("id") String id);
  /** 插入初始待执行任务，与业务平台状态提交在同一事务内。 */
  int insertWork(
      @Param("id") String id,
      @Param("queue") String queue,
      @Param("body") String body,
      @Param("caseId") String caseId,
      @Param("taskId") String taskId,
      @Param("at") long at,
      @Param("bucket") int bucket);
  /** 查询到期候选，使用队列和到期时间联合索引。 */
  List<String> due(@Param("queue") String queue, @Param("now") long now, @Param("limit") int limit);
  /** 条件更新竞争租约，返回 1 才表示取得执行权。 */
  int claim(
      @Param("id") String id,
      @Param("now") long now,
      @Param("until") long until,
      @Param("token") String token);
  /** 领取成功后查询正文和尝试次数。 */
  Item item(@Param("id") String id);
  /** 携带当前 token 完成任务，过期 token 无权更新。 */
  int complete(@Param("id") String id, @Param("token") String token, @Param("now") long now);
  /** 当前执行者设置重试或永久失败。 */
  int retry(
      @Param("id") String id,
      @Param("token") String token,
      @Param("at") long at,
      @Param("error") String error,
      @Param("state") String state);
  /** 批量查询候选 ID；固定范围隔离实例组，可选 FOR UPDATE SKIP LOCKED。 */
  List<String> dueBatch(
      @Param("queue") String queue,
      @Param("now") long now,
      @Param("limit") int limit,
      @Param("from") int from,
      @Param("to") int to,
      @Param("skipLocked") boolean skipLocked);
  /** 单 SQL 条件更新整批租约；同批 token 共用，但完成仍按 work_id + token 校验。 */
  int claimBatch(
      @Param("ids") List<String> ids,
      @Param("now") long now,
      @Param("until") long until,
      @Param("token") String token);
  /** 只读取当前批次真正抢到的任务，一次返回全部引用/正文与次数。 */
  List<Item> claimedBatch(@Param("ids") List<String> ids, @Param("token") String token);
  /** 批量延长仍由当前 token 持有且未过期的租约，返回成功行数。 */
  int renewBatch(
      @Param("items") List<Item> items, @Param("now") long now, @Param("until") long until);
  /** 从 DONE 索引选择过保留期的任务；不涉及 PENDING/DEAD 和对账结果数据。 */
  List<String> expiredDone(
      @Param("queue") String queue,
      @Param("before") long before,
      @Param("limit") int limit,
      @Param("from") int from,
      @Param("to") int to);
  /** 条件批删已完成队列元数据；历史结果、异常记录和人工操作审计均不删除。 */
  int deleteDone(@Param("ids") List<String> ids, @Param("before") long before);
  /** 指定状态的任务数。 */
  long count(@Param("state") String state);
}
