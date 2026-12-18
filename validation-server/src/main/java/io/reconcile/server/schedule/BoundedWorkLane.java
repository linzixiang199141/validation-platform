package io.reconcile.server.schedule;

import io.reconcile.store.queue.DurableQueue;
import io.reconcile.store.queue.QueueClaimOptions;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** 一个有界执行通道。先保留容量再批量领取，任务离开事务后并行执行；每批等待完成，禁止无限预取。 */
public final class BoundedWorkLane implements AutoCloseable {
  /** 此通道使用的平台队列，不连接业务库。 */
  private final DurableQueue queue;
  /** 有界固定线程池；排队数量受 batchSize 及容量信号量双重限制。 */
  private final ThreadPoolExecutor executor;
  /** 先预留再领租约，避免领到任务后没有执行容量。 */
  private final Semaphore capacity;
  /** 单次最多领取数量。 */
  private final int batchSize;
  /** 领取归属及并发模式，构造后固定。 */
  private final QueueClaimOptions options;
  /** 租约时长，包含本批内部等待时间；在途工作由独立心跳续租。 */
  private final long leaseMs;
  /** 当前领取的任务，用于批量续租；用 token 防止删除后继持有者。 */
  private final ConcurrentMap<String, DurableQueue.Item> active = new ConcurrentHashMap<>();
  /** 关闭后禁止新领取。 */
  private volatile boolean closed;
  /** 创建固定容量通道；线程数、批大小与租约由已校验的部署配置提供。 */
  public BoundedWorkLane(
      DurableQueue queue, int threads, int batchSize, long leaseMs, QueueClaimOptions options) {
    if (threads < 1 || threads > 64 || batchSize < threads || batchSize > 1000 || leaseMs < 1)
      throw new IllegalArgumentException("Invalid lane bounds");
    this.queue = Objects.requireNonNull(queue);
    this.options = Objects.requireNonNull(options);
    this.batchSize = batchSize;
    this.leaseMs = leaseMs;
    capacity = new Semaphore(batchSize);
    executor =
        new ThreadPoolExecutor(
            threads,
            threads,
            0,
            TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<Runnable>(batchSize));
  }
  /** 同一通道不重叠领取；方法返回时已提交的本批工作完成，便于手工触发和确定性测试。 */
  public synchronized int runOnce(String name, long now, Consumer<DurableQueue.Item> action) {
    if (closed) return 0;
    int reserved = capacity.availablePermits();
    if (reserved == 0 || !capacity.tryAcquire(reserved)) return 0;
    List<DurableQueue.Item> items;
    try {
      items = queue.claim(name, now, Math.min(batchSize, reserved), leaseMs, options);
    } catch (RuntimeException e) {
      capacity.release(reserved);
      throw e;
    }
    capacity.release(reserved - items.size());
    List<Future<?>> futures = new ArrayList<>();
    for (DurableQueue.Item item : items) {
      active.put(item.id, item);
      try {
        futures.add(
            executor.submit(
                () -> {
                  try {
                    action.accept(item);
                  } finally {
                    active.remove(item.id, item);
                    capacity.release();
                  }
                }));
      } catch (RejectedExecutionException rejected) {
        // 停机竞争时不静默丢任务：未提交工作保留 PENDING，租约到期后可被其他实例重新领取。
        active.remove(item.id, item);
        capacity.release();
      }
    }
    RuntimeException firstFailure = null;
    for (Future<?> future : futures) {
      try {
        future.get();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return items.size();
      } catch (ExecutionException e) {
        if (firstFailure == null)
          firstFailure =
              new IllegalStateException(
                  "Work batch failed; pending leases remain recoverable", e.getCause());
      }
    }
    if (firstFailure != null) throw firstFailure;
    return items.size();
  }
  /** 心跳独立于领取与执行线程；数据库故障后不能保证不重复执行，业务仍须保持幂等。 */
  public void renew(long now) {
    queue.renew(new ArrayList<>(active.values()), now, leaseMs);
  }
  /** shutdownNow 不会自动完成排队 Future，显式取消让等待本批的调用线程退出。 */
  private void cancelWaiting() {
    for (Runnable waiting : executor.shutdownNow()) {
      if (waiting instanceof Future<?>) ((Future<?>) waiting).cancel(false);
    }
    active.clear();
  }
  /** 停止提交并有限等待执行结束；超时任务不确认完成，其他实例可在租约到期后接管。 */
  @Override
  public void close() {
    closed = true;
    executor.shutdown();
    try {
      if (!executor.awaitTermination(5, TimeUnit.SECONDS)) cancelWaiting();
    } catch (InterruptedException e) {
      cancelWaiting();
      Thread.currentThread().interrupt();
    }
  }
}
