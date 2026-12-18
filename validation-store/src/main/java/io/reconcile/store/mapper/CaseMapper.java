package io.reconcile.store.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.reconcile.store.entity.CaseRecord;
import org.apache.ibatis.annotations.Param;

/** BaseMapper 提供代码 CRUD，lockById 演示同一 Mapper 中的 XML 自定义 SQL。 */
public interface CaseMapper extends BaseMapper<CaseRecord> {
  /** 在当前事务中锁定实例，串行处理双边到达和回报，防止丢更新。 */
  CaseRecord lockById(@Param("caseId") String caseId);
  /** 只通过来源与证据侧索引判断是否缺边，不读取JSON正文和完整规则。 */
  boolean missingEvidence(@Param("caseId") String caseId, @Param("planKey") String planKey);
}
