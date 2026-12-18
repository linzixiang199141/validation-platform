package io.reconcile.sdk.capture;

import java.util.concurrent.atomic.AtomicLong;

/** SDK 可观测计数；业务监控系统可周期读取，不包含业务 payload。 */
public final class DeliveryMetrics {
  /** 成功进入本地有界队列的事件数，不代表平台已收到。 */
  public final AtomicLong queued = new AtomicLong();
  /** 传输层确认接收的事件数，ROCKETMQ 确认与平台持久化确认语义不同。 */
  public final AtomicLong delivered = new AtomicLong();
  /** 投递阶段未能确认的事件数，含拒绝、超时和快照失败；不包含未采样请求。 */
  public final AtomicLong failed = new AtomicLong();
  /** 使用备用通道发送的次数，用于观测 ROCKETMQ 故障降级。 */
  public final AtomicLong fallback = new AtomicLong();
  /** 上下文缺失、字段提取或序列化失败的采集次数。 */
  public final AtomicLong captureFailed = new AtomicLong();
  /** ASYNC 编排队列满且选择丢弃的事件数，是 failed 的子集。 */
  public final AtomicLong dropped = new AtomicLong();
  /** ASYNC 编排队列满后由提交线程执行的次数，不代表最终发送成功。 */
  public final AtomicLong callerRuns = new AtomicLong();
  /** 显式 SYNC 模式投递次数，不含 CALLER_RUNS。 */
  public final AtomicLong synchronous = new AtomicLong();
  /** 投递编排总等待预算耗尽的次数，是 failed 的子集；远端可能已接收。 */
  public final AtomicLong timedOut = new AtomicLong();
  /** 传输隔离池饱和拒绝次数，是 failed 的子集，不再回退到业务线程执行网络调用。 */
  public final AtomicLong transportRejected = new AtomicLong();
  /** 发送器关闭后拒绝的事件数，是 failed 的子集。 */
  public final AtomicLong closedRejected = new AtomicLong();
  /** 采集根或事件的字节/深度超限次数，是 captureFailed 的子集。 */
  public final AtomicLong snapshotRejected = new AtomicLong();
  /** 正常未命中采样的请求数，不计为失败。 */
  public final AtomicLong sampledOut = new AtomicLong();
  /** 本进程同步落盘确认总数，不等于平台已接收。 */
  public final AtomicLong filePersisted = new AtomicLong();
  /** 本次启动恢复的未确认事件数；不含已持久确认的位置之前记录。 */
  public final AtomicLong fileRecovered = new AtomicLong();
  /** 收到有效上报回执的事件数；活动段可能尚未封口，不能据此推断文件已删除。 */
  public final AtomicLong fileAcknowledged = new AtomicLong();
  /** 持久文件一次发送失败后重新登记补传的总数，不等于丢失数。 */
  public final AtomicLong fileRetries = new AtomicLong();
  /** 未能确认本地持久接收的总数，包括配额、磁盘和 IO 异常。 */
  public final AtomicLong fileRejected = new AtomicLong();
  /** 无法落盘后接受到有界直发内存队列的数量；不保证重启补偿。 */
  public final AtomicLong fileDirectQueued = new AtomicLong();
  /** 磁盘读取、追加、隔离或回收异常次数。 */
  public final AtomicLong fileIoErrors = new AtomicLong();
  /** 当前待发和在途事件数，不包括隔离段内的记录。 */
  public final AtomicLong filePending = new AtomicLong();
  /** 当前需人工检查的隔离或不完整分段数。 */
  public final AtomicLong fileQuarantined = new AtomicLong();
  /** 当前数据文件总字节数，包含隔离与不完整文件。 */
  public final AtomicLong fileBufferedBytes = new AtomicLong();
  /** 当前保留的数据段总数，包含隔离与不完整文件。 */
  public final AtomicLong fileRetainedFiles = new AtomicLong();
}
