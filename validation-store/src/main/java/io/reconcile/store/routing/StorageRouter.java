package io.reconcile.store.routing;
/** 分库分表扩展点；未来必须保证实例、任务、差异和到期任务同路由，保留事务边界。 */
public interface StorageRouter {
  /** 以租户和平台实例标识选择物理分片，不能按 side 或到达日期分片导致双边分散。 */
  StorageRoute route(String tenantId, String caseId);
}
