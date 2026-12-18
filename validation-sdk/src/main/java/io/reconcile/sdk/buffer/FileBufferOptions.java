package io.reconcile.sdk.buffer;

import java.nio.file.Paths;

/** 按场景滚动分段的实例级部署配置；普通 Spring/Boot 共用，不由平台规则热更新。 */
public final class FileBufferOptions {
  /** 无法落盘时的策略；已保存的数据永不因容量不足被覆盖。 */
  public enum OverflowPolicy {
    /** 拒绝本次采集并计数，保留全部未确认文件。 */
    REJECT,
    /** 提交至原有有界异步发送池；不落盘、不在业务线程等待网络。 */
    DIRECT_SEND
  }
  /** 默认 false，保持已有内存投递；true 时要求 ASYNC。 ASYNC 只表示网络上报在后台，快照与追加在采集线程执行，并等待后台批量刷盘确认。 */
  public boolean enabled;
  /** 专属绝对目录，父目录/挂载点提前创建，每个进程独占。 重启必须复用原目录才能补传；容器临时目录丢失不会自动恢复。 */
  public String directory;
  /**
   * 写入 .identity 的稳定归属标识，例如 prod.platform-a.tenant-a.trade.instance-01。
   * 同目录重启必须匹配，防止跨环境误发；修改通道目标时由部署同步调整身份，不能写入密钥。
   */
  public String queueIdentity;
  /** 全目录数据段累计内容配额，含隔离段；默认 256 MiB，不含文件系统块与确认元数据。 */
  public long maxBytes = 256L * 1024 * 1024;
  /** 单场景累计内容额度，默认 256 MiB；一个场景积压不能突破此限制。 */
  public long maxSceneBytes = 256L * 1024 * 1024;
  /** 单段大小上限，默认 100 MiB；下一条完整记录放不下时先封口，事件不跨段。 */
  public long segmentMaxBytes = 100L * 1024 * 1024;
  /** 从创建起最多 60 秒封口，保证低流量场景也能回收已确认文件。 */
  public long segmentRollIntervalMs = 60000;
  /** 批量刷盘间隔，默认 10ms；append 等对应批次刷盘后才返回持久成功。 */
  public long flushIntervalMs = 10;
  /** 最多 1024 条事件等待刷盘；饱和时按 overflowPolicy 拒绝或异步直发。 */
  public int maxUnflushedRecords = 1024;
  /** 最多 64 个活动段句柄；超出时封口最早打开的段，所有场景共享后台线程。 */
  public int maxOpenFiles = 64;
  /** 确认位置最多每 256 次成功保存一次；整段删除前强制保存。 */
  public int checkpointRecords = 256;
  /** 持续发送时确认位置至少每秒保存；空闲段在封口/回收时保存。 */
  public long checkpointIntervalMs = 1000;
  /** 固定发送工作线程数，默认 2，范围 1..16；只并行不同文件，不并行同一文件。 */
  public int sendWorkers = 2;
  /** 默认开启通道原生批量能力；旧 HTTP 服务端需设为 false。未知通道仍逐条发送。 */
  public boolean batchEnabled = true;
  /** 每次从同段读取最多 64 条，不等待凑满；范围 1..256。 */
  public int batchMaxRecords = 64;
  /** 每批正文目标上限 256 KiB，范围 1 KiB..1 MiB；超过目标的合法单条独立发送。 */
  public int batchMaxBytes = 256 * 1024;
  /** 全目录保留数据段数量上限，默认 10000，含隔离段；不是事件条数。 */
  public int maxFiles = 10000;
  /** 追加前检查“当前用户可用空间减本次文件长度”不得小于此值，默认 512 MiB。 这是保护阈值，不是预分配的专属保留空间；其他进程仍可能同时耗盘，实际写入错误另行处理。 */
  public long minFreeBytes = 512L * 1024 * 1024;
  /** 跨轮补传的固定间隔，默认 5000ms，范围 100..3600000ms。 单轮发送内部可有 sendAttempts 次尝试；此配置不是文件保留时长，也不会到期自动删除。 */
  public long retryIntervalMs = 5000;
  /**
   * 文件不能落盘时处理“本次新事件”的策略，不改变已有积压。 REJECT 返回 false；DIRECT_SEND 尝试原有有界异步内存队列，入队也失败则拒绝。 直发分支不使用
   * CALLER_RUNS，不在业务线程等待网络，也不保证重启补偿。
   */
  public OverflowPolicy overflowPolicy = OverflowPolicy.REJECT;

  /** 校验配置格式与范围；关闭时不要求目录和身份。 本方法不操作磁盘，文件系统锁、原子 rename、目录同步能力由 FileEvidenceBuffer 初始化验证。 */
  public void validate() {
    if (!enabled) return;
    if (directory == null
        || !Paths.get(directory).isAbsolute()
        || queueIdentity == null
        || !queueIdentity.matches("[A-Za-z0-9_.:-]{1,200}")
        || maxBytes < 1024
        || maxBytes > 1024L * 1024 * 1024 * 1024
        || maxSceneBytes < 1024
        || maxSceneBytes > 1024L * 1024 * 1024 * 1024
        || segmentMaxBytes < 1024
        || segmentMaxBytes > 1024L * 1024 * 1024
        || segmentRollIntervalMs < 100
        || segmentRollIntervalMs > 86400000
        || flushIntervalMs < 1
        || flushIntervalMs > 1000
        || maxUnflushedRecords < 1
        || maxUnflushedRecords > 100000
        || maxOpenFiles < 1
        || maxOpenFiles > 1024
        || checkpointRecords < 1
        || checkpointRecords > 100000
        || checkpointIntervalMs < 100
        || checkpointIntervalMs > 60000
        || sendWorkers < 1
        || sendWorkers > 16
        || batchMaxRecords < 1
        || batchMaxRecords > 256
        || batchMaxBytes < 1024
        || batchMaxBytes > 1024 * 1024
        || maxFiles < 1
        || maxFiles > 100000
        || minFreeBytes < 0
        || retryIntervalMs < 100
        || retryIntervalMs > 3600000
        || overflowPolicy == null)
      throw new IllegalArgumentException("Invalid file buffer limits, directory or identity");
  }
  /** 校验后复制所有参数，供 Publisher 固定本实例行为；不会创建目录、复制文件或进行配置热更新。 */
  public FileBufferOptions snapshot() {
    validate();
    FileBufferOptions o = new FileBufferOptions();
    o.enabled = enabled;
    o.directory = directory;
    o.queueIdentity = queueIdentity;
    o.maxBytes = maxBytes;
    o.maxSceneBytes = maxSceneBytes;
    o.segmentMaxBytes = segmentMaxBytes;
    o.segmentRollIntervalMs = segmentRollIntervalMs;
    o.flushIntervalMs = flushIntervalMs;
    o.maxUnflushedRecords = maxUnflushedRecords;
    o.maxOpenFiles = maxOpenFiles;
    o.checkpointRecords = checkpointRecords;
    o.checkpointIntervalMs = checkpointIntervalMs;

    o.sendWorkers = sendWorkers;
    o.batchEnabled = batchEnabled;
    o.batchMaxRecords = batchMaxRecords;
    o.batchMaxBytes = batchMaxBytes;
    o.maxFiles = maxFiles;
    o.minFreeBytes = minFreeBytes;
    o.retryIntervalMs = retryIntervalMs;
    o.overflowPolicy = overflowPolicy;
    return o;
  }
}
