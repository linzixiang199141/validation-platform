package io.reconcile.store.mapper;

import io.reconcile.store.entity.StorageRows.*;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/** 固定关系表的类型化SQL入口，参数全部绑定，调用者保持Spring事务边界。 */
public interface PlatformSqlMapper {
  /** 新增不可变场景方案，调用者负责事务及幂等。 */
  int insertPlanRow(PlanRow row);
  /** 新增方案要求的数据侧及上报身份，调用者负责事务及幂等。 */
  int insertSourceRow(SourceRow row);
  /** 新增按内容摘要定位的不可变规则定义，调用者负责事务及幂等。 */
  int insertRuleRow(RuleRow row);
  /** 新增方案中的不可变执行器配置，调用者负责事务及幂等。 */
  int insertExecutorRow(ExecutorRow row);
  /** 新增方案到规则的关联及顺序，调用者负责事务及幂等。 */
  int insertBindingRow(BindingRow row);
  /** 新增每实例每侧一行的不可变采集数据，调用者负责事务及幂等。 */
  int insertEvidenceRow(EvidenceRow row);
  /** 新增独立事件去重账本，调用者负责事务及幂等。 */
  int insertInboxRow(InboxRow row);
  /** 新增执行任务元数据与当前报告状态，调用者负责事务及幂等。 */
  int insertTaskRow(TaskRow row);
  /** 新增每任务每检查项的不可变结果，调用者负责事务及幂等。 */
  int insertCheckRow(CheckRow row);
  /** 新增异常当前处理状态，调用者负责事务及幂等。 */
  int insertFindingRow(FindingRow row);
  /** 新增异常处理轨迹，一次变化一行，调用者负责事务及幂等。 */
  int insertHistoryRow(HistoryRow row);
  /** 新增追加的认定事件头，调用者负责事务及幂等。 */
  int insertOutcomeRow(OutcomeRow row);
  /** 新增认定时已到数据侧的引用，调用者负责事务及幂等。 */
  int insertOutcomeEvidenceRow(OutcomeEvidenceRow row);
  /** 新增认定时各任务状态，防止历史读到未来报告，调用者负责事务及幂等。 */
  int insertOutcomeTaskRow(OutcomeTaskRow row);
  /** 新增可选远程worker任务元数据，调用者负责事务及幂等。 */
  int insertExecutionRow(ExecutionRow row);
  /** 新增可选远程worker的固定检查项，调用者负责事务及幂等。 */
  int insertExecutionRuleRow(ExecutionRuleRow row);
  /** 新增可选远程worker收到的各侧证据，调用者负责事务及幂等。 */
  int insertExecutionEvidenceRow(ExecutionEvidenceRow row);
  /** 新增可选远程worker逐条报告缓存，调用者负责事务及幂等。 */
  int insertSdkCheckRow(SdkCheckRow row);
  /** 读取不可变场景方案。 */
  PlanRow plan(@Param("planKey") String planKey);
  /** 读取方案要求的数据侧及上报身份列表。 */
  List<SourceRow> sources(@Param("planKey") String planKey);
  /** 读取按内容摘要定位的不可变规则定义。 */
  RuleRow rule(@Param("ruleId") String ruleId);
  /** 读取方案中的不可变执行器配置列表。 */
  List<ExecutorRow> executors(@Param("planKey") String planKey);
  /** 读取方案到规则的关联及顺序列表。 */
  List<BindingRow> bindings(@Param("planKey") String planKey);
  /** 读取每实例每侧一行的不可变采集数据列表。 */
  List<EvidenceRow> evidence(@Param("caseId") String caseId);
  /** 读取独立事件去重账本。 */
  InboxRow inbox(@Param("eventKey") String eventKey);
  /** 读取执行任务元数据与当前报告状态列表。 */
  List<TaskRow> tasks(@Param("caseId") String caseId);
  /** 读取执行任务元数据与当前报告状态。 */
  TaskRow task(@Param("taskId") String taskId);
  /** 读取每任务每检查项的不可变结果列表。 */
  List<CheckRow> checks(@Param("taskId") String taskId);
  /** 读取异常当前处理状态。 */
  FindingRow finding(@Param("caseId") String caseId);
  /** 读取异常处理轨迹，一次变化一行列表。 */
  List<HistoryRow> history(@Param("caseId") String caseId);
  /** 读取认定时已到数据侧的引用列表。 */
  List<OutcomeEvidenceRow> outcomeEvidence(@Param("outcomeId") String outcomeId);
  /** 读取认定时各任务状态，防止历史读到未来报告列表。 */
  List<OutcomeTaskRow> outcomeTasks(@Param("outcomeId") String outcomeId);
  /** 读取可选远程worker任务元数据。 */
  ExecutionRow execution(@Param("taskId") String taskId);
  /** 读取可选远程worker任务元数据并锁定当前行。 */
  ExecutionRow lockExecution(@Param("taskId") String taskId);
  /** 读取可选远程worker的固定检查项列表。 */
  List<ExecutionRuleRow> executionRules(@Param("taskId") String taskId);
  /** 读取可选远程worker收到的各侧证据列表。 */
  List<ExecutionEvidenceRow> executionEvidence(@Param("taskId") String taskId);
  /** 读取可选远程worker逐条报告缓存列表。 */
  List<SdkCheckRow> sdkChecks(@Param("taskId") String taskId);
  /** 按主键更新执行任务元数据与当前报告状态。 */
  int updateTask(TaskRow row);
  /** 按主键更新异常当前处理状态。 */
  int updateFinding(FindingRow row);
  /** 在执行租约到期后重新领取，返回更新行数。 */
  int claimExecution(
      @Param("taskId") String taskId,
      @Param("token") String token,
      @Param("until") long until,
      @Param("now") long now);
  /** 仅当前执行者可以提交完成状态。 */
  int completeExecution(
      @Param("taskId") String taskId, @Param("token") String token, @Param("costMs") long costMs);
  /** 按单库游标有界读取认定事件。 */
  List<OutcomeRow> listOutcomes(@Param("after") long after, @Param("limit") int limit);
  /** 查询可选远程执行状态，保留诊断调用契约。 */
  String selectSdkExecutionState(@Param("task_id") String taskId);
  /** 只允许XML白名单内的诊断计数。 */
  long countTable(@Param("table") String table);
}
