/** 采集投递的编辑默认值，最终合法性由后端校验。 */
/** 与 DeliveryOptions 默认值一致；导入旧草稿时仅补齐缺少字段，服务端仍执行最终校验。 */
const deliveryDefaults = {
  deliveryMode: "ASYNC",
  overflowPolicy: "DROP_AND_COUNT",
  workerThreads: 2,
  queueCapacity: 1024,
  sendAttempts: 3,
  sendTimeoutMs: 3000,
  maxSnapshotBytes: 1048576,
  maxSnapshotDepth: 32,
  shutdownTimeoutMs: 10000,
};

export { deliveryDefaults };
