package io.reconcile.store.mapper;

import io.reconcile.api.model.ObservabilityModels.*;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/** 结果页面专用只读投影，SQL 统一放在 XML；身份是可信后端参数，不能由请求体传入。 */
public interface ObservabilityMapper {
  /** 读取有权限的实例摘要，额外一条用于判断下一页或容量超限。 */
  List<CaseRow> cases(
      @Param("principal") String principal,
      @Param("q") Query query,
      @Param("rowLimit") int rowLimit);
  /** 详情元数据，调用方必须先鉴权。 */
  CaseRow summary(@Param("caseId") String caseId);
  /** 查询已授权实例的异常规则投影；ids 必须非空，结果最多 rowLimit 条。 */
  List<FailureRow> failures(@Param("ids") List<String> ids, @Param("rowLimit") int rowLimit);
}
