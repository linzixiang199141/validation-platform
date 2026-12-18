package io.reconcile.store.queue;

/** 固定分桶领取配置。256 个逻辑桶与实例数无关，扩容只改变归属范围，不重算历史任务。 */
public final class QueueClaimOptions {
  /** 领取模式：兼容条件批抢，或显式启用数据库行锁跳过。 */
  public enum Mode {
    OPTIMISTIC,
    SKIP_LOCKED
  }
  /** 全桶兼容模式，不要求数据库支持 SKIP LOCKED。 */
  public static final QueueClaimOptions DEFAULT = new QueueClaimOptions(0, 255, Mode.OPTIMISTIC);
  /** 本 Worker 负责的起始桶，包含边界。 */
  public final int bucketFrom;
  /** 本 Worker 负责的结束桶，包含边界；所有分组必须覆盖 0..255。 */
  public final int bucketTo;
  /** 领取模式，实例启动后不可热切换。 */
  public final Mode mode;
  /** 校验静态部署分工，不接受从采集事件传入桶范围。 */
  public QueueClaimOptions(int from, int to, Mode mode) {
    if (from < 0 || to > 255 || from > to || mode == null)
      throw new IllegalArgumentException("Invalid work bucket range/mode");
    this.bucketFrom = from;
    this.bucketTo = to;
    this.mode = mode;
  }
  /** 按稳定工作 ID 的 UTF-8 CRC32 分桶；MySQL 迁移使用相同算法。 */
  public static int bucket(String id) {
    java.util.zip.CRC32 crc = new java.util.zip.CRC32();
    crc.update(id.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    return (int) (crc.getValue() % 256);
  }
}
