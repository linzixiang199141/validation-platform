package io.reconcile.server.notification;

import io.reconcile.api.model.NotificationModels.*;
import io.reconcile.api.security.TenantContext;
import io.reconcile.server.monitoring.PlatformMetrics;
import io.reconcile.server.monitoring.PlatformMetrics.WorkEvent;
import io.reconcile.server.schedule.WorkRetryPolicy;
import io.reconcile.store.Database;
import io.reconcile.store.mapper.*;
import io.reconcile.store.queue.DurableQueue;
import java.util.concurrent.*;
import java.util.function.LongSupplier;

/** 每个租户一个独立通知线程，单次只领取一项；慢渠道不占用比对线程或数据库事务。 */
public final class NotificationWorker implements AutoCloseable {
  /** 当前资源所属租户；单租户为default。 */
  private final String tenant;
  /** 固定数据库，禁止从消息体选库。 */
  private final Database db;
  /** 固定渠道注册表。 */
  private final NotificationRegistry registry;
  /** 有限重试和退避配置。 */
  private final WorkRetryPolicy retry;
  /** 可测试时钟。 */
  private final LongSupplier clock;
  /** 共用运行指标。 */
  private final PlatformMetrics metrics;
  /** 单线程有界串行发送；没有额外内存消息队列。 */
  private final ScheduledExecutorService executor;
  /** 装配后由容器显式启动。 */
  public NotificationWorker(
      String tenant,
      Database db,
      NotificationRegistry registry,
      WorkRetryPolicy retry,
      LongSupplier clock,
      PlatformMetrics metrics) {
    this.tenant = tenant;
    this.db = db;
    this.registry = registry;
    this.retry = retry;
    this.clock = clock;
    this.metrics = metrics;
    executor =
        Executors.newSingleThreadScheduledExecutor(
            r -> {
              Thread t = new Thread(r, "notification-" + tenant);
              t.setDaemon(true);
              return t;
            });
  }
  /** 固定延迟限制发送频率；关闭总开关不启动线程。 */
  public void start(long pollMs) {
    if (registry.enabled())
      executor.scheduleWithFixedDelay(
          () -> {
            try {
              tick();
            } catch (RuntimeException e) {
              metrics.work(WorkEvent.SCHEDULER_ERROR);
            }
          },
          pollMs,
          pollMs,
          TimeUnit.MILLISECONDS);
  }
  /** 领取一项、封存、事务外发送，再携带租约确认；进程崩溃可能重复投递，ID和内容保持不变。 */
  public void tick() {
    if (!registry.enabled()) return;
    try (TenantContext ignored = TenantContext.open(tenant)) {
      DurableQueue queue = new DurableQueue(db);
      for (DurableQueue.Item item :
          queue.claim(NotificationService.QUEUE, clock.getAsLong(), 1, 30000)) {
        try {
          Delivery d =
              db.tx(
                  c -> {
                    NotificationMapper m = db.mapper(NotificationMapper.class);
                    Delivery row = m.lockDelivery(item.taskId);
                    if (row == null) throw new IllegalStateException("NOTIFICATION_MISSING");
                    m.seal(row.deliveryId);
                    row.sealed = true;
                    return row;
                  });
          Packet packet =
              db.read(
                  c -> {
                    Packet p = new Packet();
                    p.deliveryId = d.deliveryId;
                    p.tenantId = tenant;
                    p.appId = d.appId;
                    p.sceneId = d.sceneId;
                    p.eventType = d.eventType;
                    p.resolution = d.resolution;
                    p.eventCount = d.eventCount;
                    p.firstAt = d.firstAt;
                    p.lastAt = d.lastAt;
                    p.samples = db.mapper(NotificationMapper.class).events(d.deliveryId, null, 10);
                    return p;
                  });
          registry.send(d, packet);
          boolean done =
              db.tx(
                  c -> {
                    if (db.mapper(WorkMapper.class).complete(item.id, item.token, clock.getAsLong())
                        != 1) return false;
                    db.mapper(NotificationMapper.class).delivered(d.deliveryId, clock.getAsLong());
                    return true;
                  });
          if (done) metrics.work(WorkEvent.NOTIFICATION_OK);
        } catch (Exception e) {
          boolean dead = retry.exhausted(item.attempts, false);
          // 不保存异常消息：URL、令牌或远端响应可能包含敏感信息。
          String error =
              e instanceof NotificationDeliveryException
                  ? ((NotificationDeliveryException) e).safeCode()
                  : e instanceof java.net.SocketTimeoutException
                      ? "CHANNEL_TIMEOUT"
                      : e instanceof java.net.ConnectException
                          ? "CHANNEL_CONNECTION_FAILED"
                          : "CHANNEL_DELIVERY_FAILED";
          boolean changed =
              db.tx(
                  c ->
                      db.mapper(WorkMapper.class)
                              .retry(
                                  item.id,
                                  item.token,
                                  retry.nextAt(clock.getAsLong(), item.attempts),
                                  error,
                                  dead ? "DEAD" : "PENDING")
                          == 1);
          if (changed)
            metrics.work(dead ? WorkEvent.NOTIFICATION_DEAD : WorkEvent.NOTIFICATION_RETRY);
        }
      }
    }
  }
  /** 停止领取，给已开始的有限超时网络调用留出退出时间。 */
  public void close() {
    executor.shutdown();
    try {
      if (!executor.awaitTermination(10, TimeUnit.SECONDS)) executor.shutdownNow();
    } catch (InterruptedException e) {
      executor.shutdownNow();
      Thread.currentThread().interrupt();
    }
  }
}
