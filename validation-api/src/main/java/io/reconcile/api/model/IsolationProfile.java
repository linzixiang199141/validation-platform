package io.reconcile.api.model;
/** 接入方资源隔离契约；由平台运维配置，不能直接信任事件中由业务方自报的路由字段。 */
public class IsolationProfile {
  /** 接入方/租户标识；本期沿用 ScenePlan.appId，不额外引入冲突的租户字段。 */
  public String tenantId;
  /** 资源组标识，可供未来映射独立消费集群、线程池、存储分片。 */
  public String resourceGroup = "shared";
  /** 存储路由策略名称；本期只实现 SINGLE，禁止仅靠配置开启尚未实现的分片。 */
  public String storagePolicy = "SINGLE";
  /** HTTP 消费代理 Bean 名称；代理自身负责不同 alias、凭据、超时。 */
  public String httpClientRef;
  /** ROCKETMQ 生产端实例引用，用于不同集群或生产者账号。 */
  public String rocketmqProducerRef;
  /** 数据上报 Topic；可在已有 RocketMqEvidenceTransport 构造参数中生效。 */
  public String evidenceTopic;
  /** 消费组标识；由 ROCKETMQ 部署配置使用，框架不擅自创建消费组。 */
  public String consumerGroup;
  /** 到期检查 Topic 预留；本期仍有平台持久到期索引兜底。 */
  public String deadlineTopic;
  /** 执行资源池名称预留；本期调度仍为共享池，不能当作已实现租户限流。 */
  public String executionPool = "shared";
  /** 每接入方并发上限预留；0 表示本期未启用，不代表无限容量保证。 */
  public int maxConcurrent;
  /** 每秒接收事件上限预留；0 表示本期未启用。 */
  public int ingestQps;
}
