package io.reconcile.api.transport;

import io.reconcile.api.model.Models.*;

/** 平台可导出为 HTTP 的接口契约。代理/提供端由部署集成，普通 SDK 只调用证据上报。 */
public interface ValidationGateway {
  /** 接收单侧固定结果，在事务内执行去重、归组、权限校验和任务登记。 */
  Receipt submitEvidence(EvidenceEvent event);

  /** 验证执行者、任务摘要和规则覆盖；幂等保存完整回报后汇总实例状态。 */
  Receipt reportValidation(ValidationReport report);

  /** 鉴权后读取实例快照，禁止跨应用未授权查询。 */
  CaseView queryCase(String caseId);
}
