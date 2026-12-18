package io.reconcile.sdk.capture;

import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.support.Json;
import io.reconcile.api.transport.BatchEvidenceTransport;
import io.reconcile.api.transport.EvidenceBatch;
import io.reconcile.api.transport.EvidenceTransport;
import io.reconcile.sdk.buffer.FileBufferOptions;
import io.reconcile.sdk.buffer.FileEvidenceBuffer;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** 可配置投递器；保留原类名和构造器，支持异步、同步及有界传输隔离，文件模式提供本地持久补传，内存模式不承诺崩溃补偿。 */
public final class AsyncEvidencePublisher implements AutoCloseable {
  /** 实际发送通道，可组合 ROCKETMQ、HTTP 和故障降级。 */
  private final EvidenceTransport transport;
  /** 创建时复制的配置，外部修改不影响运行中的池。 */
  private final DeliveryOptions options;
  /** 异步投递编排池；满后按显式策略丢弃或在调用线程等待。 */
  private final ThreadPoolExecutor executor;
  /** 真正执行阻塞传输的隔离池；即使客户端不响应中断，也不会无限增加线程。 */
  private final ThreadPoolExecutor transportExecutor;
  /** 用于公共 publish 入口的有界不可变快照。 */
  private final BoundedSnapshot snapshots;
  /** 采集、排队和发送指标，可接入接入方现有监控。 */
  public final DeliveryMetrics metrics;
  /** 开启时先同步落盘，独立后台恢复补传；关闭时保留未确认数据。 */
  private final FileEvidenceBuffer fileBuffer;
  /** 关闭后统一拒绝，不能用 CALLER_RUNS 绕过生命周期。 */
  private final AtomicBoolean closed = new AtomicBoolean();

  /** 兼容原接入方式，默认异步、两线程、队列满丢弃。 */
  public AsyncEvidencePublisher(
      EvidenceTransport transport, int capacity, int attempts, DeliveryMetrics metrics) {
    this(transport, legacyOptions(capacity, attempts), metrics);
  }

  /** 注入实例级配置；参数错误启动即失败，事件运行时错误只计数并返回失败。 */
  public AsyncEvidencePublisher(
      EvidenceTransport transport, DeliveryOptions options, DeliveryMetrics metrics) {
    this.transport = Objects.requireNonNull(transport, "transport");
    this.options = Objects.requireNonNull(options, "options").snapshot();
    this.metrics = Objects.requireNonNull(metrics, "metrics");
    snapshots = new BoundedSnapshot(this.options);
    executor = pool("reconcile-publisher");
    transportExecutor = pool("reconcile-transport");
    fileBuffer =
        this.options.fileBuffer.enabled
            ? new FileEvidenceBuffer(
                this.options.fileBuffer,
                this.options.maxSnapshotBytes,
                metrics,
                new FileEvidenceBuffer.Sender() {
                  /** 文件补传复用已有传输隔离、超时和有限重试，不直接运行宿主网络代码。 */
                  public boolean send(EvidenceEvent event) {
                    DeliveryTask task = new DeliveryTask(event);
                    task.run();
                    return task.success;
                  }
                  /** 原生 HTTP 批量走传输隔离池；其他通道保留逐条回执语义。 */
                  public int sendBatch(List<EvidenceEvent> events) {
                    if (!AsyncEvidencePublisher.this.options.fileBuffer.batchEnabled
                        || !(transport instanceof BatchEvidenceTransport))
                      return FileEvidenceBuffer.Sender.super.sendBatch(events);
                    return deliverBatch(events);
                  }
                })
            : null;
  }

  /** 将原构造参数转成公共默认配置。 */
  private static DeliveryOptions legacyOptions(int capacity, int attempts) {
    DeliveryOptions options = new DeliveryOptions();
    options.queueCapacity = capacity;
    options.sendAttempts = attempts;
    return options;
  }

  /** 每个池都有固定线程和有限队列；拒绝必须显式处理，避免静默丢失 Future。 */
  private ThreadPoolExecutor pool(final String prefix) {
    final AtomicInteger sequence = new AtomicInteger();
    return new ThreadPoolExecutor(
        options.workerThreads,
        options.workerThreads,
        0,
        TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<Runnable>(options.queueCapacity),
        new ThreadFactory() {
          /** 守护线程不阻止进程退出，线程名区分编排与传输。 */
          public Thread newThread(Runnable task) {
            Thread thread = new Thread(task, prefix + "-" + sequence.incrementAndGet());
            thread.setDaemon(true);
            return thread;
          }
        },
        new ThreadPoolExecutor.AbortPolicy());
  }

  /** 返回配置副本供采集器固定快照限额；不允许外部直接修改运行配置。 */
  public DeliveryOptions options() {
    return options.snapshot();
  }

  /**
   * 固定快照后投递。异步 true 仅表示接收；同步或调用线程回退的 true 表示收到传输确认。 Broker 确认不等于平台落库。普通采集和投递异常不抛给业务；致命 JVM
   * 错误不作吞掉承诺。
   *
   * <p>文件模式先同步落盘；成功返回 true 表示本地保存。若配置 DIRECT_SEND 且落盘失败， 内存降级入队也可能返回 true，需要结合
   * filePersisted/fileDirectQueued 区分可靠性。 未获得有效传输回执时，后台文件队列不会删除事件。
   */
  public boolean publish(EvidenceEvent input) {
    if (closed.get()) return rejectClosed();
    final EvidenceEvent event;
    try {
      event = snapshots.copy(Objects.requireNonNull(input, "event"), EvidenceEvent.class);
    } catch (RuntimeException error) {
      metrics.captureFailed.incrementAndGet();
      if (error instanceof BoundedSnapshot.SnapshotLimitException)
        metrics.snapshotRejected.incrementAndGet();
      metrics.failed.incrementAndGet();
      return false;
    }
    if (closed.get()) return rejectClosed();
    if (fileBuffer != null) {
      // 先在当前线程持久保存快照，成功后由文件队列后台发送，不再重复进入内存队列。
      if (fileBuffer.append(event)) return true;
      if (closed.get()) return rejectClosed();
      // 未确认落盘时可选择弱化为内存异步接受；true 此时不再代表持久接收。
      if (options.fileBuffer.overflowPolicy == FileBufferOptions.OverflowPolicy.DIRECT_SEND) {
        try {
          executor.execute(new DeliveryTask(event));
          metrics.queued.incrementAndGet();
          metrics.fileDirectQueued.incrementAndGet();
          return true;
        } catch (RejectedExecutionException full) {
          metrics.dropped.incrementAndGet();
        }
      }
      metrics.failed.incrementAndGet();
      return false;
    }
    DeliveryTask task = new DeliveryTask(event);
    if (options.deliveryMode == DeliveryOptions.DeliveryMode.SYNC) {
      metrics.synchronous.incrementAndGet();
      task.run();
      return task.success;
    }
    try {
      executor.execute(task);
      metrics.queued.incrementAndGet();
      return true;
    } catch (RejectedExecutionException full) {
      if (closed.get() || executor.isShutdown()) return rejectClosed();
      if (options.overflowPolicy == DeliveryOptions.OverflowPolicy.CALLER_RUNS) {
        metrics.callerRuns.incrementAndGet();
        task.run();
        return task.success;
      }
      metrics.dropped.incrementAndGet();
      metrics.failed.incrementAndGet();
      return false;
    }
  }

  /** 关闭拒绝单独计数，不混入队列满丢弃。 */
  private boolean rejectClosed() {
    metrics.closedRejected.incrementAndGet();
    metrics.failed.incrementAndGet();
    return false;
  }

  /** 一个已固定快照的编排任务；可以在工作线程或提交线程执行，总等待预算一致。 */
  private final class DeliveryTask implements Runnable {
    /** 属于当前任务的独立数据副本。 */
    private final EvidenceEvent event;
    /** 同步执行完成后的确认结果；异步调用者不读取。 */
    private boolean success;

    /** 只保存已快照化的事件，不持有可变的业务入参。 */
    DeliveryTask(EvidenceEvent event) {
      this.event = event;
    }

    /** 总预算包含传输池排队、重试和退避；超时后取消，不能强杀忽略中断的客户端。 */
    public void run() {
      Future<Boolean> pending = null;
      long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(options.sendTimeoutMs);
      try {
        pending =
            transportExecutor.submit(
                new Callable<Boolean>() {
                  /** 传输代码始终在隔离池运行，调用线程只编排并有界等待。 */
                  public Boolean call() throws Exception {
                    return sendWithRetries(event, deadline);
                  }
                });
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) throw new TimeoutException();
        success = pending.get(remaining, TimeUnit.NANOSECONDS);
        if (success) metrics.delivered.incrementAndGet();
      } catch (TimeoutException timeout) {
        metrics.timedOut.incrementAndGet();
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
      } catch (RejectedExecutionException saturated) {
        metrics.transportRejected.incrementAndGet();
      } catch (ExecutionException failed) {
        if (failed.getCause() instanceof TimeoutException) metrics.timedOut.incrementAndGet();
      } catch (RuntimeException failed) {
        // 包含关闭取消；运行时发送失败不覆盖业务返回值或原始异常。
      } finally {
        if (pending != null && !pending.isDone()) {
          pending.cancel(true);
          transportExecutor.remove((Runnable) pending);
        }
        if (!success) metrics.failed.incrementAndGet();
      }
    }
  }

  /** 有限重试，每次使用独立副本和相同 eventId；不在超时或中断后启动后续重试。 */
  private boolean sendWithRetries(EvidenceEvent event, long deadline) throws Exception {
    for (int attempt = 0; attempt < options.sendAttempts; attempt++) {
      if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
      if (System.nanoTime() >= deadline) throw new TimeoutException();
      try {
        Receipt receipt = transport.send(Json.copy(event, EvidenceEvent.class));
        if (receipt != null
            && receipt.id != null
            && !receipt.id.isEmpty()
            && ("ACCEPTED".equals(receipt.status)
                || "DUPLICATE".equals(receipt.status)
                || "BROKER_ACCEPTED".equals(receipt.status))) return true;
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw interrupted;
      } catch (Exception error) {
        if (error instanceof ProtocolException
            && ((ProtocolException) error).status < 500
            && ((ProtocolException) error).status != 429) return false;
      }
      if (attempt + 1 < options.sendAttempts) {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) throw new TimeoutException();
        TimeUnit.NANOSECONDS.sleep(
            Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(50L * (attempt + 1))));
      }
    }
    return false;
  }

  /** 整个批次共享总超时预算；网络异常有限重试，部分成功立即返回前缀，剩余项留待文件补传。 */
  private int deliverBatch(List<EvidenceEvent> events) {
    Future<Integer> pending = null;
    int confirmed = 0;
    long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(options.sendTimeoutMs);
    try {
      pending =
          transportExecutor.submit(
              () -> {
                for (int attempt = 0; attempt < options.sendAttempts; attempt++) {
                  if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                  if (System.nanoTime() >= deadline) throw new TimeoutException();
                  try {
                    EvidenceBatch.Request request = new EvidenceBatch.Request();
                    for (EvidenceEvent event : events)
                      request.events.add(Json.copy(event, EvidenceEvent.class));
                    EvidenceBatch.Response response =
                        ((BatchEvidenceTransport) transport).sendBatch(request);
                    return EvidenceBatch.confirmedPrefix(events, response);
                  } catch (InterruptedException e) {
                    throw e;
                  } catch (IllegalArgumentException e) {
                    return 0;
                  } catch (Exception e) {
                    if (e instanceof ProtocolException
                        && ((ProtocolException) e).status < 500
                        && ((ProtocolException) e).status != 429) return 0;
                  }
                  if (attempt + 1 < options.sendAttempts) {
                    long left = deadline - System.nanoTime();
                    if (left <= 0) throw new TimeoutException();
                    TimeUnit.NANOSECONDS.sleep(
                        Math.min(left, TimeUnit.MILLISECONDS.toNanos(50L * (attempt + 1))));
                  }
                }
                return 0;
              });
      long left = deadline - System.nanoTime();
      if (left <= 0) throw new TimeoutException();
      confirmed = pending.get(left, TimeUnit.NANOSECONDS);
    } catch (TimeoutException e) {
      metrics.timedOut.addAndGet(events.size());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } catch (RejectedExecutionException e) {
      metrics.transportRejected.addAndGet(events.size());
    } catch (ExecutionException e) {
      if (e.getCause() instanceof TimeoutException) metrics.timedOut.addAndGet(events.size());
    } catch (RuntimeException e) {
      /* 关闭或取消，仅计失败，不影响业务。 */
    } finally {
      if (pending != null && !pending.isDone()) {
        pending.cancel(true);
        transportExecutor.remove((Runnable) pending);
      }
      metrics.delivered.addAndGet(confirmed);
      metrics.failed.addAndGet(events.size() - confirmed);
    }
    return confirmed;
  }

  /** 当前编排队列待处理数量，不包含正在执行或 SYNC/CALLER_RUNS 等待的请求。 */
  public int queueSize() {
    return executor.getQueue().size();
  }

  /** 当前仍在传输池执行的调用数，可发现忽略中断而持续占用线程的客户端。 */
  public int activeTransportCount() {
    return transportExecutor.getActiveCount();
  }

  /** 停止接收并有限排空；未开始任务计入失败，取消传输队列的 Future 以唤醒等待线程。 */
  public void close() {
    if (!closed.compareAndSet(false, true)) return;
    if (fileBuffer != null) fileBuffer.close(options.shutdownTimeoutMs);
    executor.shutdown();
    try {
      if (!executor.awaitTermination(options.shutdownTimeoutMs, TimeUnit.MILLISECONDS))
        metrics.failed.addAndGet(executor.shutdownNow().size());
    } catch (InterruptedException interrupted) {
      metrics.failed.addAndGet(executor.shutdownNow().size());
      Thread.currentThread().interrupt();
    } finally {
      for (Runnable task : transportExecutor.shutdownNow())
        if (task instanceof Future<?>) ((Future<?>) task).cancel(true);
    }
  }
}
