package io.reconcile.store.mapper;

import io.reconcile.api.model.WorkOperationsModels.*;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/** 内部工作运维SQL；查询限量，补投在行锁下完成，审计与更新同事务。 */
public interface WorkOperationsMapper {
  /** 不读取payload_json的有界分页。 */
  List<Work> list(@Param("q") Query q, @Param("limit") int limit);
  /** 读取任务元信息，不锁定。 */
  Work get(@Param("id") String id);
  /** 串行化同一工作的人工操作及与后台领取的竞争。 */
  Work lock(@Param("id") String id);
  /** 返回冻结正文，仅供内部复核消息类型与关联ID，不返回网页。 */
  String payload(@Param("id") String id);
  /** 解除失败状态并清空旧租约，旧工作者凭据永远不能提交。 */
  int restart(@Param("id") String id, @Param("at") long at, @Param("now") long now);
  /** 按幂等命令ID读取审计。 */
  Audit audit(@Param("requestId") String requestId);
  /** 读取命令内容摘要，用于拒绝同ID不同内容。 */
  String commandDigest(@Param("requestId") String requestId);
  /** 与补投同事务追加操作审计，失败时工作状态回滚。 */
  int insertAudit(@Param("a") Audit a, @Param("digest") String digest);
  /** 时间倒序的最近50条审计。 */
  List<Audit> history(@Param("q") HistoryQuery query);
}
