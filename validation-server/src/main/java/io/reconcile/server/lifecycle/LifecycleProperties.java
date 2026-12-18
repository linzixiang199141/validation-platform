package io.reconcile.server.lifecycle;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** 数据生命周期部署配置；默认不写归档不补偿，读归档仍装配，切勿迁移后更换已使用的命名空间。 */
@ConfigurationProperties("validation.server.lifecycle")
public class LifecycleProperties {
  /** 是否执行归档写入和在线大字段清理；默认关闭。 */
  private boolean enabled = false;
  /** 获取是否执行归档写入和在线大字段清理；默认关闭。 */
  public boolean getEnabled() {
    return enabled;
  }
  /** 配置是否执行归档写入和在线大字段清理；默认关闭。 */
  public void setEnabled(boolean value) {
    enabled = value;
  }
  /** 本地持久归档根目录；多实例必须共享，同库不同部署必须一致。 */
  private String directory = "./data/archive";
  /** 获取本地持久归档根目录；多实例必须共享，同库不同部署必须一致。 */
  public String getDirectory() {
    return directory;
  }
  /** 配置本地持久归档根目录；多实例必须共享，同库不同部署必须一致。 */
  public void setDirectory(String value) {
    directory = value;
  }
  /** 单租户存储命名空间；多租户使用可信租户ID。 */
  private String namespace = "default";
  /** 获取单租户存储命名空间；多租户使用可信租户ID。 */
  public String getNamespace() {
    return namespace;
  }
  /** 配置单租户存储命名空间；多租户使用可信租户ID。 */
  public void setNamespace(String value) {
    namespace = value;
  }
  /** 每个租户归档轮次完成后的等待毫秒，不能小于1000。 */
  private long pollMs = 60000;
  /** 获取每个租户归档轮次完成后的等待毫秒，不能小于1000。 */
  public long getPollMs() {
    return pollMs;
  }
  /** 配置每个租户归档轮次完成后的等待毫秒，不能小于1000。 */
  public void setPollMs(long value) {
    pollMs = value;
  }
  /** 每轮只处理一个终态，最多读取的候选数，范围1至500。 */
  private int batchSize = 100;
  /** 获取每轮只处理一个终态，最多读取的候选数，范围1至500。 */
  public int getBatchSize() {
    return batchSize;
  }
  /** 配置每轮只处理一个终态，最多读取的候选数，范围1至500。 */
  public void setBatchSize(int value) {
    batchSize = value;
  }
  /** MATCH/PASS/OBSERVED保留毫秒，默认7天；0表示不归档。 */
  private long successRetentionMs = 604800000L;
  /** 获取MATCH/PASS/OBSERVED保留毫秒，默认7天；0表示不归档。 */
  public long getSuccessRetentionMs() {
    return successRetentionMs;
  }
  /** 配置MATCH/PASS/OBSERVED保留毫秒，默认7天；0表示不归档。 */
  public void setSuccessRetentionMs(long value) {
    successRetentionMs = value;
  }
  /** 已关闭DIFF/ERROR/UNCOMPARABLE保留毫秒，默认30天；0关闭。 */
  private long resolvedRetentionMs = 2592000000L;
  /** 获取已关闭DIFF/ERROR/UNCOMPARABLE保留毫秒，默认30天；0关闭。 */
  public long getResolvedRetentionMs() {
    return resolvedRetentionMs;
  }
  /** 配置已关闭DIFF/ERROR/UNCOMPARABLE保留毫秒，默认30天；0关闭。 */
  public void setResolvedRetentionMs(long value) {
    resolvedRetentionMs = value;
  }
  /** 已关闭MISSING保留毫秒，默认30天；OPEN不归档。 */
  private long missingRetentionMs = 2592000000L;
  /** 获取已关闭MISSING保留毫秒，默认30天；OPEN不归档。 */
  public long getMissingRetentionMs() {
    return missingRetentionMs;
  }
  /** 配置已关闭MISSING保留毫秒，默认30天；OPEN不归档。 */
  public void setMissingRetentionMs(long value) {
    missingRetentionMs = value;
  }
  /** 单实例归档最大字节数，默认8MiB；超限跳过且告警。 */
  private int maxEntryBytes = 8388608;
  /** 获取单实例归档最大字节数，默认8MiB；超限跳过且告警。 */
  public int getMaxEntryBytes() {
    return maxEntryBytes;
  }
  /** 配置单实例归档最大字节数，默认8MiB；超限跳过且告警。 */
  public void setMaxEntryBytes(int value) {
    maxEntryBytes = value;
  }
  /** 单个归档段最大字节数，默认100MiB；达到上限提前封口。 */
  private long maxBatchBytes = 104857600L;
  /** 获取单个归档段最大字节数，默认100MiB；达到上限提前封口。 */
  public long getMaxBatchBytes() {
    return maxBatchBytes;
  }
  /** 配置单个归档段最大字节数，默认100MiB；达到上限提前封口。 */
  public void setMaxBatchBytes(long value) {
    maxBatchBytes = value;
  }
  /** 是否启用低频超时补偿；与归档开关独立，默认关闭。 */
  private boolean compensationEnabled = false;
  /** 获取是否启用低频超时补偿；与归档开关独立，默认关闭。 */
  public boolean getCompensationEnabled() {
    return compensationEnabled;
  }
  /** 配置是否启用低频超时补偿；与归档开关独立，默认关闭。 */
  public void setCompensationEnabled(boolean value) {
    compensationEnabled = value;
  }
  /** 每轮补偿完成后的等待毫秒，最小1000。 */
  private long compensationIntervalMs = 60000;
  /** 获取每轮补偿完成后的等待毫秒，最小1000。 */
  public long getCompensationIntervalMs() {
    return compensationIntervalMs;
  }
  /** 配置每轮补偿完成后的等待毫秒，最小1000。 */
  public void setCompensationIntervalMs(long value) {
    compensationIntervalMs = value;
  }
  /** 正常截止时间后额外等待毫秒，默认5分钟；不修改业务deadline。 */
  private long compensationGraceMs = 300000;
  /** 获取正常截止时间后额外等待毫秒，默认5分钟；不修改业务deadline。 */
  public long getCompensationGraceMs() {
    return compensationGraceMs;
  }
  /** 配置正常截止时间后额外等待毫秒，默认5分钟；不修改业务deadline。 */
  public void setCompensationGraceMs(long value) {
    compensationGraceMs = value;
  }
  /** 每轮分别读取最多多少实例和任务，范围1至500。 */
  private int compensationBatchSize = 100;
  /** 获取每轮分别读取最多多少实例和任务，范围1至500。 */
  public int getCompensationBatchSize() {
    return compensationBatchSize;
  }
  /** 配置每轮分别读取最多多少实例和任务，范围1至500。 */
  public void setCompensationBatchSize(int value) {
    compensationBatchSize = value;
  }
  /** 启动前校验容量、周期及保留期，防止负值造成误清理或忙轮询。 */
  public void validate() {
    if (directory == null
        || directory.trim().isEmpty()
        || namespace == null
        || namespace.trim().isEmpty()
        || pollMs < 1000
        || compensationIntervalMs < 1000
        || compensationGraceMs < 1000
        || successRetentionMs < 0
        || resolvedRetentionMs < 0
        || missingRetentionMs < 0
        || batchSize < 1
        || batchSize > 500
        || compensationBatchSize < 1
        || compensationBatchSize > 500
        || maxEntryBytes < 1024
        || maxEntryBytes > 67108864
        || maxBatchBytes < maxEntryBytes
        || maxBatchBytes > 1073741824L)
      throw new IllegalArgumentException("Invalid lifecycle retention, interval or capacity");
  }
}
