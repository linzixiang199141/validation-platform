package io.reconcile.server.schedule;
/** 平台内部三类队列共用的有限重试策略；不可变实例在启动时校验，人工补投开启新一轮。 */
public final class WorkRetryPolicy {
  /** 默认最多领取20次，每次失败线性退避500毫秒，最大10秒。 */
  public static final WorkRetryPolicy DEFAULT = new WorkRetryPolicy(20, 500, 10000);
  /** 每轮最大领取次数，包含首次执行。 */
  private final int maxAttempts;
  /** 首次失败的退避毫秒，之后乘以本轮领取次数。 */
  private final long initialDelayMs;
  /** 退避上限，限制恢复等待时间。 */
  private final long maxDelayMs;
  /** 显式限制预算范围，错误部署参数在启动时拒绝。 */
  public WorkRetryPolicy(int maxAttempts, long initialDelayMs, long maxDelayMs) {
    if (maxAttempts < 1
        || maxAttempts > 1000
        || initialDelayMs < 100
        || maxDelayMs < initialDelayMs
        || maxDelayMs > 3600000)
      throw new IllegalArgumentException(
          "Retry requires attempts 1..1000 and 100 <= initialDelayMs <= maxDelayMs <= 3600000");
    this.maxAttempts = maxAttempts;
    this.initialDelayMs = initialDelayMs;
    this.maxDelayMs = maxDelayMs;
  }
  /** 不可重试错误立即终止；其它错误达到本轮领取上限时转死信。 */
  public boolean exhausted(int attempts, boolean permanent) {
    return permanent || attempts >= maxAttempts;
  }
  /** 计算下次允许领取时间；方法无等待，不阻塞工作线程。 */
  public long nextAt(long now, int attempts) {
    return Math.addExact(now, Math.min(maxDelayMs, Math.max(1L, attempts) * initialDelayMs));
  }
}
