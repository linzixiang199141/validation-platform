package io.reconcile.server.schedule;

import io.reconcile.store.queue.QueueClaimOptions;

/** 普通 Spring 和 Boot 共用的部署配置；Worker 在装配时复制并校验，不随 Bean 后续修改改变。 */
public final class WorkSchedulingOptions {
  /** 领取方式；SKIP_LOCKED 仅支持 MySQL 8 及以上，启动时校验。 */
  private QueueClaimOptions.Mode claimMode = QueueClaimOptions.Mode.OPTIMISTIC;
  /** 读取：领取方式；SKIP_LOCKED 仅支持 MySQL 8 及以上，启动时校验。 */
  public QueueClaimOptions.Mode getClaimMode() {
    return claimMode;
  }
  /** 设置：领取方式；SKIP_LOCKED 仅支持 MySQL 8 及以上，启动时校验；启动前统一校验。 */
  public void setClaimMode(QueueClaimOptions.Mode value) {
    claimMode = value;
  }
  /** 此实例负责的起始逻辑桶，含边界。 */
  private int bucketFrom = 0;
  /** 读取：此实例负责的起始逻辑桶，含边界。 */
  public int getBucketFrom() {
    return bucketFrom;
  }
  /** 设置：此实例负责的起始逻辑桶，含边界；启动前统一校验。 */
  public void setBucketFrom(int value) {
    bucketFrom = value;
  }
  /** 此实例负责的结束逻辑桶，含边界；所有部署组须覆盖 0..255。 */
  private int bucketTo = 255;
  /** 读取：此实例负责的结束逻辑桶，含边界；所有部署组须覆盖 0..255。 */
  public int getBucketTo() {
    return bucketTo;
  }
  /** 设置：此实例负责的结束逻辑桶，含边界；所有部署组须覆盖 0..255；启动前统一校验。 */
  public void setBucketTo(int value) {
    bucketTo = value;
  }
  /** 每通道一次最多领取的任务数，同时限制在途数量，范围 1..1000。 */
  private int batchSize = 64;
  /** 读取：每通道一次最多领取的任务数，同时限制在途数量，范围 1..1000。 */
  public int getBatchSize() {
    return batchSize;
  }
  /** 设置：每通道一次最多领取的任务数，同时限制在途数量，范围 1..1000；启动前统一校验。 */
  public void setBatchSize(int value) {
    batchSize = value;
  }
  /** 到期检查的独立线程数，范围 1..64 且不超过 batchSize。 */
  private int deadlineThreads = 4;
  /** 读取：到期检查的独立线程数，范围 1..64 且不超过 batchSize。 */
  public int getDeadlineThreads() {
    return deadlineThreads;
  }
  /** 设置：到期检查的独立线程数，范围 1..64 且不超过 batchSize；启动前统一校验。 */
  public void setDeadlineThreads(int value) {
    deadlineThreads = value;
  }
  /** MQ 发送的独立线程数，范围 1..64 且不超过 batchSize。 */
  private int outboundThreads = 4;
  /** 读取：MQ 发送的独立线程数，范围 1..64 且不超过 batchSize。 */
  public int getOutboundThreads() {
    return outboundThreads;
  }
  /** 设置：MQ 发送的独立线程数，范围 1..64 且不超过 batchSize；启动前统一校验。 */
  public void setOutboundThreads(int value) {
    outboundThreads = value;
  }
  /** 无任务或完成有限轮次后等待的毫秒数，至少 10。 */
  private long pollIntervalMs = 100;
  /** 读取：无任务或完成有限轮次后等待的毫秒数，至少 10。 */
  public long getPollIntervalMs() {
    return pollIntervalMs;
  }
  /** 设置：无任务或完成有限轮次后等待的毫秒数，至少 10；启动前统一校验。 */
  public void setPollIntervalMs(long value) {
    pollIntervalMs = value;
  }
  /** 每次唤醒最多连续处理的批次数，范围 1..100；不足一批即结束。 */
  private int maxBatchesPerPoll = 4;
  /** 读取：每次唤醒最多连续处理的批次数，范围 1..100；不足一批即结束。 */
  public int getMaxBatchesPerPoll() {
    return maxBatchesPerPoll;
  }
  /** 设置：每次唤醒最多连续处理的批次数，范围 1..100；不足一批即结束；启动前统一校验。 */
  public void setMaxBatchesPerPoll(int value) {
    maxBatchesPerPoll = value;
  }
  /** 到期及发送工作租约毫秒数，范围 3000..3600000；每三分之一周期续租。 */
  private long leaseMs = 30000;
  /** 读取：到期及发送工作租约毫秒数，范围 3000..3600000；每三分之一周期续租。 */
  public long getLeaseMs() {
    return leaseMs;
  }
  /** 设置：到期及发送工作租约毫秒数，范围 3000..3600000；每三分之一周期续租；启动前统一校验。 */
  public void setLeaseMs(long value) {
    leaseMs = value;
  }
  /** 成功任务保留毫秒数；0 关闭清理，启用时至少保留一小时。 */
  private long doneRetentionMs = 0;
  /** 读取：成功任务保留毫秒数；0 关闭清理，启用时至少保留一小时。 */
  public long getDoneRetentionMs() {
    return doneRetentionMs;
  }
  /** 设置：成功任务保留毫秒数；0 关闭清理，启用时至少保留一小时；启动前统一校验。 */
  public void setDoneRetentionMs(long value) {
    doneRetentionMs = value;
  }
  /** 每个队列每次最多清理的成功任务数，范围 1..1000。 */
  private int cleanupBatchSize = 500;
  /** 读取：每个队列每次最多清理的成功任务数，范围 1..1000。 */
  public int getCleanupBatchSize() {
    return cleanupBatchSize;
  }
  /** 设置：每个队列每次最多清理的成功任务数，范围 1..1000；启动前统一校验。 */
  public void setCleanupBatchSize(int value) {
    cleanupBatchSize = value;
  }
  /** 已完成任务清理间隔毫秒数，至少 1000。 */
  private long cleanupIntervalMs = 60000;
  /** 读取：已完成任务清理间隔毫秒数，至少 1000。 */
  public long getCleanupIntervalMs() {
    return cleanupIntervalMs;
  }
  /** 设置：已完成任务清理间隔毫秒数，至少 1000；启动前统一校验。 */
  public void setCleanupIntervalMs(long value) {
    cleanupIntervalMs = value;
  }
  /** 生成稳定分桶配置；桶是任务领取归属，不表示数据库已物理分表。 */
  public QueueClaimOptions claimOptions() {
    return new QueueClaimOptions(bucketFrom, bucketTo, claimMode);
  }
  /** 校验所有容量并复制，禁止危险的无界线程数、忙循环及瞬间删除历史任务。 */
  public WorkSchedulingOptions snapshot() {
    claimOptions();
    if (batchSize < 1
        || batchSize > 1000
        || deadlineThreads < 1
        || deadlineThreads > 64
        || outboundThreads < 1
        || outboundThreads > 64
        || deadlineThreads > batchSize
        || outboundThreads > batchSize
        || pollIntervalMs < 10
        || pollIntervalMs > 60000
        || maxBatchesPerPoll < 1
        || maxBatchesPerPoll > 100
        || leaseMs < 3000
        || leaseMs > 3600000
        || (doneRetentionMs != 0 && doneRetentionMs < 3600000)
        || cleanupBatchSize < 1
        || cleanupBatchSize > 1000
        || cleanupIntervalMs < 1000)
      throw new IllegalArgumentException("Invalid work scheduling capacity/interval/retention");
    WorkSchedulingOptions copy = new WorkSchedulingOptions();
    copy.claimMode = claimMode;
    copy.bucketFrom = bucketFrom;
    copy.bucketTo = bucketTo;
    copy.batchSize = batchSize;
    copy.deadlineThreads = deadlineThreads;
    copy.outboundThreads = outboundThreads;
    copy.pollIntervalMs = pollIntervalMs;
    copy.maxBatchesPerPoll = maxBatchesPerPoll;
    copy.leaseMs = leaseMs;
    copy.doneRetentionMs = doneRetentionMs;
    copy.cleanupBatchSize = cleanupBatchSize;
    copy.cleanupIntervalMs = cleanupIntervalMs;
    return copy;
  }
}
