package io.reconcile.store.routing;
/** 本期唯一可用存储策略；不动态改写表名、不启用多库事务。 */
public final class SingleStorageRouter implements StorageRouter {
  /** 所有数据路由到同一平台数据源，后续通过实现新策略与迁移流程演进。 */
  public StorageRoute route(String tenantId, String caseId) {
    if (tenantId == null || caseId == null)
      throw new IllegalArgumentException("tenant/case required");
    return new StorageRoute("platformDataSource", 0);
  }
}
