package io.reconcile.store.routing;
/** 存储物理路由描述；由可信路由策略生成，禁止直接拼接业务上报的表名。 */
public final class StorageRoute {
  /** 数据源逻辑名称，由容器管理。 */
  public final String dataSource;
  /** 分片号，本期单表固定为 0。 */
  public final int shard;
  /** 构造可信物理路由；当前返回值只用于扩展契约与诊断。 */
  public StorageRoute(String dataSource, int shard) {
    this.dataSource = dataSource;
    this.shard = shard;
  }
}
