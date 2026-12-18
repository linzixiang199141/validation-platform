package io.reconcile.sdk.capture;

import io.reconcile.sdk.buffer.FileBufferOptions;

/** SDK 实例级采集与投递配置；普通 Spring、Boot 和工作台生成物共用，启动时固定。 */
public class DeliveryOptions {
  /** 投递编排所在的线程；快照始终在采集时固定，不能异步读取可变业务对象。 */
  public enum DeliveryMode {
    /** 默认方式：调用线程固定快照后入队，后台等待上报确认。 */
    ASYNC,
    /** 调用线程等待上报结果，等待时间受 sendTimeoutMs 约束。 */
    SYNC
  }

  /** ASYNC 编排队列满时的策略；SYNC 模式不使用此策略。 */
  public enum OverflowPolicy {
    /** 丢弃本次采集事件并计数，publish 返回 false。 */
    DROP_AND_COUNT,
    /** 由提交线程执行投递编排并等待结果，会增加业务或事务回调耗时。 */
    CALLER_RUNS
  }

  /** 默认为异步投递；同步仅改变等待方式，不改变采集和事务提交时机。 */
  public DeliveryMode deliveryMode = DeliveryMode.ASYNC;
  /** 默认队列满即丢弃；关闭后的发送一律拒绝，不回退至调用线程。 */
  public OverflowPolicy overflowPolicy = OverflowPolicy.DROP_AND_COUNT;
  /** 编排池和传输隔离池各自的固定线程数，范围 1..64；SYNC 仅使用传输池。 */
  public int workerThreads = 2;
  /** 两个池各自的有界队列容量，范围 1..100000，不共享业务线程池。 */
  public int queueCapacity = 1024;
  /**
   * 单轮投递最多尝试次数，范围 1..10；永久协议错误、中断或预算耗尽会结束本轮。 文件模式下本轮未确认的数据仍保留，经过 fileBuffer.retryIntervalMs 再开始下一轮。
   */
  public int sendAttempts = 3;
  /** 单事件开始投递编排后的总等待预算，范围 1..60000ms，含传输排队、重试及退避。 */
  public long sendTimeoutMs = 3000;
  /**
   * 采集根和完整上报事件各自的 UTF-8 字节上限，默认 1 MiB，可配置 1024..1048576。 文件模式复用此值限制单条 JSON，每条记录另加 36
   * 字节长度和摘要头；超大事件拒绝，不拆分或截断。
   */
  public int maxSnapshotBytes = 1024 * 1024;
  /** JSON 对象和数组最大嵌套层数，范围 4..128，包含采集根或事件包装层。 */
  public int maxSnapshotDepth = 32;
  /** 关闭时排空编排队列的最长等待时间，范围 0..60000ms；超时取消剩余任务。 */
  public long shutdownTimeoutMs = 10000;

  /** 可选文件持久缓冲；开启时只能使用 ASYNC，默认关闭。 */
  public FileBufferOptions fileBuffer = new FileBufferOptions();

  /** 统一校验启动和工作台配置；拒绝无界队列、无界重试及非法枚举。 */
  public void validate() {
    if (fileBuffer == null) throw new IllegalArgumentException("fileBuffer required");
    fileBuffer.validate();
    if (fileBuffer.enabled && deliveryMode != DeliveryMode.ASYNC)
      throw new IllegalArgumentException("File buffering requires ASYNC delivery");
    if (deliveryMode == null
        || overflowPolicy == null
        || workerThreads < 1
        || workerThreads > 64
        || queueCapacity < 1
        || queueCapacity > 100000
        || sendAttempts < 1
        || sendAttempts > 10
        || sendTimeoutMs < 1
        || sendTimeoutMs > 60000
        || maxSnapshotBytes < 1024
        || maxSnapshotBytes > 1048576
        || maxSnapshotDepth < 4
        || maxSnapshotDepth > 128
        || shutdownTimeoutMs < 0
        || shutdownTimeoutMs > 60000) {
      throw new IllegalArgumentException("Invalid delivery mode, pool, timeout or snapshot bounds");
    }
  }

  /** 复制公共配置，不复制业务绑定；防止容器 Bean 或草稿在初始化后改变运行策略。 */
  public DeliveryOptions snapshot() {
    validate();
    DeliveryOptions copy = new DeliveryOptions();
    copy.fileBuffer = fileBuffer.snapshot();
    copy.deliveryMode = deliveryMode;
    copy.overflowPolicy = overflowPolicy;
    copy.workerThreads = workerThreads;
    copy.queueCapacity = queueCapacity;
    copy.sendAttempts = sendAttempts;
    copy.sendTimeoutMs = sendTimeoutMs;
    copy.maxSnapshotBytes = maxSnapshotBytes;
    copy.maxSnapshotDepth = maxSnapshotDepth;
    copy.shutdownTimeoutMs = shutdownTimeoutMs;
    return copy;
  }
}
