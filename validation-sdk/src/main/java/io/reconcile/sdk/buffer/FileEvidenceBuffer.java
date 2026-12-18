package io.reconcile.sdk.buffer;

import io.reconcile.api.model.Models.EvidenceEvent;
import io.reconcile.api.support.Json;
import io.reconcile.sdk.capture.DeliveryMetrics;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.util.*;

/**
 * 按租户、应用、场景分段的持久缓冲。事件顺序追加，默认 100 MiB 或 60 秒封口。 每条记录为 4 字节长度、32 字节 SHA-256、原始 JSON；不跨文件拆分事件。 append
 * 等待批量 force 完成才返回 true，网络在独立线程持续发送，不等文件写满。 确认位置按段批量持久化；只有封口、全部确认且确认位置落盘后才能删除整段。
 * 重启可能重投最后一批已发送事件，平台必须按原 eventId 幂等。 损坏段整体隔离保留，不跳过失败记录、不删除未确认内容。目录不可跨进程共享。
 */
public final class FileEvidenceBuffer implements AutoCloseable {
  /** 同 JVM 先登记路径，避免重复打开锁文件影响 POSIX 锁。 */
  private static final Set<Path> LOCAL_OWNERS =
      Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<Path, Boolean>());
  /** 帧头字节数；正文长度不包含此头。 */
  private static final int HEADER = 36;
  /** 有效上报回执返回 true；不要求等待对账结论。 */
  public interface Sender {
    /** 复用已有通道的有界超时和回执检查。 */
    boolean send(EvidenceEvent event);
    /** 返回连续成功条数；默认复用单条发送，首条失败立即停止。 */
    default int sendBatch(List<EvidenceEvent> events) {
      int count = 0;
      for (EvidenceEvent event : events) {
        if (!send(event)) break;
        count++;
      }
      return count;
    }
  }
  /** 本地部署选项快照。 */
  private final FileBufferOptions options;
  /** 与 Publisher 共享的事件计数、分段占用指标。 */
  private final DeliveryMetrics metrics;
  /** 独立后台线程调用，不能持磁盘状态锁访问网络。 */
  private final Sender sender;
  /** 实例独占目录；场景用安全摘要前缀区分，业务标识不直接拼路径。 */
  private final Path directory;
  /** 完整事件 JSON 上限，另受单段大小约束。 */
  private final int maxRecordBytes;
  /** 已登记规范路径。 */
  private Path ownedPath;
  /** 操作系统锁的生命周期通道。 */
  private FileChannel lockChannel;
  /** 进程独占锁。 */
  private FileLock lock;
  /** 每场景最多一个活动段，插入顺序用于淘汰最早打开的句柄。 */
  private final LinkedHashMap<String, Segment> active = new LinkedHashMap<String, Segment>();
  /** 所有正常段，不持有逐事件正文或索引。 */
  private final Set<Segment> segments = new HashSet<Segment>();
  /** 有未刷盘记录的活动段，批量刷盘只遍历此集合。 */
  private final Set<Segment> dirty = new HashSet<Segment>();
  /** 待调度段，轮转一个有界批次保证不同段均有机会；同段失败不越过。 */
  private final ArrayDeque<Segment> ready = new ArrayDeque<Segment>();
  /** 同场景所有保留段的内容占用，含隔离段。 */
  private final Map<String, Long> sceneBytes = new HashMap<String, Long>();
  /** 独立刷盘与滚动线程，网络慢不阻塞持久确认。 */
  private final Thread flusher;
  /** 每目录一个生命周期协调线程，管理固定数量发送者，复用上层有界传输池。 */
  private final Thread worker;
  /** 关闭后禁止追加；受实例锁保护。 */
  private boolean stopped;
  /** IO 不确定后拒绝新追加，重启重新盘点。 */
  private boolean storageHealthy = true;
  /** 全部保留数据段的内容字节数，不含文件系统块开销和少量确认文件。 */
  private long bytes;
  /** 数据段数，含隔离段；不是事件数。 */
  private int files;
  /** 已写但尚未完成 force 的事件数，有上限，防止并发等待无界增长。 */
  private int unflushed;

  /** 一段的常驻状态；内存随段数增长，不随事件数增长。 */
  private static final class Segment {
    /** 文件基名（场景摘要加随机标识），不随封口变化。 */
    final String base;
    /** 租户/应用/场景组合摘要。 */
    final String key;
    /** 当前 active/sealed 路径。 */
    Path path;
    /** 活动段追加句柄；封口后关闭。 */
    FileChannel channel;
    /** 创建的单调时间，用于低流量滚动。 */
    final long created = System.nanoTime();
    /** 已追加字节数。 */
    long size;
    /** 完成 force 的可发送字节边界。 */
    long committed;
    /** 连续确认字节位置，不能越过失败记录。 */
    long ack;
    /** 已持久化确认位置。 */
    long savedAck;
    /** 剩余未确认记录数。 */
    long remaining;
    /** 本段未刷盘记录数。 */
    int unsynced;
    /** 距上次确认位置保存的成功条数。 */
    int checkpointCount;
    /** 最近保存确认位置的单调时间。 */
    long checkpointAt = System.nanoTime();
    /** 重试时刻；只保存在内存，重启立即重试。 */
    long due;
    /** 是否已封口，封口后不可追加。 */
    boolean sealed;
    /** 是否已在调度队列。 */
    boolean queued;
    /** 网络发送中，刷盘不能重复调度此段。 */
    boolean sending;
    /** 隔离后唤醒尚未刷盘的提交者，不能让其永久等待。 */
    boolean quarantined;
    /** 创建正常段的元数据，不读取正文。 */
    Segment(String base, Path path) {
      this.base = base;
      this.key = base.substring(0, 64);
      this.path = path;
    }
  }
  /** 启动校验归属、恢复分段和确认位置，再启动刷盘、协调与配置数量的发送线程。 */
  public FileEvidenceBuffer(
      FileBufferOptions options, int maxRecordBytes, DeliveryMetrics metrics, Sender sender) {
    this.options = options.snapshot();
    this.maxRecordBytes = maxRecordBytes;
    this.metrics = metrics;
    this.sender = sender;
    this.directory = Paths.get(options.directory);
    try {
      initialize();
    } catch (Exception e) {
      release();
      throw new IllegalArgumentException(
          "Cannot initialize exclusive segment buffer: " + e.getMessage(), e);
    }
    flusher =
        new Thread(
            new Runnable() {
              public void run() {
                flushLoop();
              }
            },
            "reconcile-segment-flush");
    flusher.setDaemon(true);
    worker =
        new Thread(
            new Runnable() {
              public void run() {
                coordinate();
              }
            },
            "reconcile-segment-send");
    worker.setDaemon(true);
    flusher.start();
    worker.start();
  }
  /** 创建私有目录、获取独占锁、校验格式和目标身份，拒绝接管旧格式未发送数据。 */
  private void initialize() throws Exception {
    if (!Files.exists(directory)) {
      // 挂载点/父目录由部署预先创建；只创建最后一级，确保可同步其父目录项。
      Files.createDirectory(
          directory,
          PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
      try (FileChannel parent = FileChannel.open(directory.getParent(), StandardOpenOption.READ)) {
        parent.force(true);
      }
    }
    if (Files.isSymbolicLink(directory) || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS))
      throw new IOException("Buffer directory must be a real directory");
    Path realPath = directory.toRealPath();
    if (!LOCAL_OWNERS.add(realPath)) throw new IOException("Buffer directory already in this JVM");
    ownedPath = realPath;
    Path lockPath = directory.resolve(".lock");
    if (Files.isSymbolicLink(lockPath)) throw new IOException("Invalid lock file");
    lockChannel = FileChannel.open(lockPath, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
    lock = lockChannel.tryLock();
    if (lock == null) throw new IOException("Buffer directory already in use");
    byte[] owner =
        ("reconcile-java-segment-v2\n" + options.queueIdentity).getBytes(StandardCharsets.UTF_8);
    Path identity = directory.resolve(".identity");
    if (Files.exists(identity, LinkOption.NOFOLLOW_LINKS)) {
      if (Files.isSymbolicLink(identity)
          || Files.size(identity) > 512
          || !Arrays.equals(Files.readAllBytes(identity), owner))
        throw new IOException(
            "Buffer identity/format mismatch: drain legacy files using the previous SDK before upgrading; never delete pending data");
    } else {
      try (DirectoryStream<Path> entries = Files.newDirectoryStream(directory)) {
        for (Path p : entries)
          if (!p.getFileName().toString().equals(".lock"))
            throw new IOException("Nonempty buffer without identity");
      }
      Path tmp = directory.resolve(".identity.tmp");
      writeSynced(tmp, owner);
      Files.move(tmp, identity, StandardCopyOption.ATOMIC_MOVE);
      syncDirectory();
    }
    syncDirectory(); // 不支持目录持久化的平台在启动时失败，不能假装落盘成功。
    recover();
    updateUsage();
  }

  /** 恢复时流式校验帧和确认边界，不把整个 100 MiB 文件加载到内存。旧活动段封口后补传。 */
  private void recover() throws Exception {
    List<Path> metadata = new ArrayList<Path>();
    try (DirectoryStream<Path> entries = Files.newDirectoryStream(directory)) {
      for (Path p : entries) {
        String name = p.getFileName().toString();
        if (name.equals(".identity") || name.equals(".lock")) continue;
        if (Files.isSymbolicLink(p)
            || !Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)
            || !name.matches("[a-f0-9]{64}-[a-f0-9-]{36}\\.(active|sealed|bad|ack|acktmp)"))
          throw new IOException("Unrecognized segment entry");
        if (name.endsWith(".ack") || name.endsWith(".acktmp")) {
          metadata.add(p);
          continue;
        }
        if (++files > 100000) throw new IOException("Recovery segment limit exceeded");
        long size = Files.size(p);
        bytes += size;
        String base = name.substring(0, name.lastIndexOf('.'));
        Segment s = new Segment(base, p);
        s.size = size;
        addScene(s.key, size);
        if (name.endsWith(".bad")) {
          metrics.fileQuarantined.incrementAndGet();
          continue;
        }
        try {
          long checkpoint = readCheckpoint(s);
          long offset = 0;
          boolean boundary = checkpoint == 0;
          try (FileChannel in = FileChannel.open(p, StandardOpenOption.READ)) {
            while (offset < size) {
              byte[] body = readFrame(in, offset, size);
              offset += HEADER + body.length;
              if (offset == checkpoint) boundary = true;
              if (offset > checkpoint) s.remaining++;
            }
          }
          if (!boundary) throw new IOException("Checkpoint does not identify a frame boundary");
          s.ack = checkpoint;
          s.savedAck = checkpoint;
          s.committed = size;
          if (name.endsWith(".active")) {
            Path sealed = directory.resolve(base + ".sealed");
            Files.move(p, sealed, StandardCopyOption.ATOMIC_MOVE);
            s.path = sealed;
          }
          s.sealed = true;
          segments.add(s);
          metrics.filePending.addAndGet(s.remaining);
          metrics.fileRecovered.addAndGet(s.remaining);
          schedule(s);
        } catch (Exception corrupt) {
          Files.move(p, directory.resolve(base + ".bad"), StandardCopyOption.ATOMIC_MOVE);
          metrics.fileQuarantined.incrementAndGet();
          metrics.fileIoErrors.incrementAndGet();
        }
      }
    }
    // 删除中断的确认临时文件，以及数据段已删除后遗留的确认文件；从不删除数据段。
    for (Path p : metadata) {
      String name = p.getFileName().toString();
      String base = name.substring(0, name.lastIndexOf('.'));
      if (name.endsWith(".acktmp")
          || (!Files.exists(directory.resolve(base + ".active"))
              && !Files.exists(directory.resolve(base + ".sealed"))
              && !Files.exists(directory.resolve(base + ".bad")))) Files.deleteIfExists(p);
    }
    syncDirectory();
  }
  /** 构造不可碰撞的组合键，再摘要化避免路径穿越与敏感标识暴露。 */
  private String sceneKey(EvidenceEvent e) throws Exception {
    return hex(
        MessageDigest.getInstance("SHA-256")
            .digest(
                Json.write(Arrays.asList(e.tenantId, e.appId, e.sceneId))
                    .getBytes(StandardCharsets.UTF_8)));
  }
  /** 只负责摘要十六进制编码。 */
  private static String hex(byte[] data) {
    StringBuilder b = new StringBuilder();
    for (byte v : data) b.append(String.format("%02x", v & 255));
    return b.toString();
  }
  /** 调整场景额度，空场景及时从内存移除。 */
  private void addScene(String key, long delta) {
    long n = sceneBytes.containsKey(key) ? sceneBytes.get(key) : 0;
    n += delta;
    if (n == 0) sceneBytes.remove(key);
    else sceneBytes.put(key, n);
  }
  /** 同场景顺序追加。并发提交共享一次 force；返回 true 仍明确表示本地持久接收。 */
  public synchronized boolean append(EvidenceEvent event) {
    if (stopped) return false;
    try {
      byte[] body = Json.write(event).getBytes(StandardCharsets.UTF_8);
      int length = HEADER + body.length;
      String key = sceneKey(event);
      long used = sceneBytes.containsKey(key) ? sceneBytes.get(key) : 0;
      if (!storageHealthy
          || body.length > maxRecordBytes
          || length > options.segmentMaxBytes
          || unflushed >= options.maxUnflushedRecords
          || length > options.maxBytes - bytes
          || length > options.maxSceneBytes - used
          || Files.getFileStore(directory).getUsableSpace() - length - 4096
              < options.minFreeBytes) {
        metrics.fileRejected.incrementAndGet();
        return false;
      }
      Segment s = active.get(key);
      if (s != null && s.size + length > options.segmentMaxBytes) {
        seal(s);
        s = null;
      }
      if (s == null) {
        if (files >= options.maxFiles) {
          metrics.fileRejected.incrementAndGet();
          return false;
        }
        if (active.size() >= options.maxOpenFiles) seal(active.values().iterator().next());
        String base = key + "-" + UUID.randomUUID();
        s = new Segment(base, directory.resolve(base + ".active"));
        s.channel =
            FileChannel.open(
                s.path,
                new HashSet<OpenOption>(
                    Arrays.<OpenOption>asList(
                        StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        active.put(key, s);
        segments.add(s);
        files++;
        syncDirectory();
      }
      ByteBuffer data =
          ByteBuffer.allocate(length)
              .putInt(body.length)
              .put(MessageDigest.getInstance("SHA-256").digest(body))
              .put(body);
      data.flip();
      while (data.hasRemaining()) s.channel.write(data);
      s.size += length;
      bytes += length;
      addScene(key, length);
      s.remaining++;
      s.unsynced++;
      unflushed++;
      dirty.add(s);
      metrics.filePending.incrementAndGet();
      updateUsage();
      long target = s.size;
      // wait 释放状态锁，其他请求可以继续追加进入同一刷盘批次；不等待任何网络。
      boolean interrupted = false;
      while (s.committed < target && storageHealthy && !stopped && !s.quarantined) {
        try {
          wait();
        } catch (InterruptedException e) {
          interrupted = true;
        }
      }
      if (interrupted) Thread.currentThread().interrupt();
      if (s.committed >= target) {
        metrics.filePersisted.incrementAndGet();
        return true;
      }
      metrics.fileRejected.incrementAndGet();
      return false;
    } catch (Exception error) {
      storageHealthy = false;
      metrics.fileIoErrors.incrementAndGet();
      metrics.fileRejected.incrementAndGet();
      notifyAll();
      return false;
    }
  }
  /** 调度正常段；活动段只有完整刷盘的记录可以发送。 */
  private void schedule(Segment s) {
    if (!s.queued && !s.sending && (s.ack < s.committed || s.sealed)) {
      s.queued = true;
      ready.addLast(s);
    }
  }
  /** force 成功后发布发送边界并唤醒持久接收等待者。 */
  private void force(Segment s) throws IOException {
    if (s.unsynced > 0) {
      s.channel.force(true);
      s.committed = s.size;
      unflushed -= s.unsynced;
      s.unsynced = 0;
      dirty.remove(s);
      schedule(s);
      notifyAll();
    }
  }
  /** 大小、时间、句柄上限或关闭触发封口；先 force 再改名并同步目录。 */
  private void seal(Segment s) throws IOException {
    if (s.sealed) return;
    if (!storageHealthy) throw new IOException("Uncertain storage; preserve original segment");
    force(s);
    s.channel.close();
    s.channel = null;
    Path to = directory.resolve(s.base + ".sealed");
    Files.move(s.path, to, StandardCopyOption.ATOMIC_MOVE);
    s.path = to;
    s.sealed = true;
    active.remove(s.key);
    syncDirectory();
    schedule(s);
  }
  /** 固定线程批量刷盘；循环间隔控制批次，不因为每条 append 唤醒而逐条 force。 */
  private void flushLoop() {
    try {
      while (true) {
        Thread.sleep(options.flushIntervalMs);
        synchronized (this) {
          if (stopped) return;
          if (!storageHealthy) continue;
          try {
            for (Segment s : new ArrayList<Segment>(dirty)) force(s);
            long now = System.nanoTime();
            for (Segment s : new ArrayList<Segment>(active.values()))
              if (now - s.created >= options.segmentRollIntervalMs * 1000000L) seal(s);
          } catch (Exception e) {
            storageHealthy = false;
            metrics.fileIoErrors.incrementAndGet();
            notifyAll();
          }
        }
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
  /** 读取一条长度受限且摘要一致的记录，offset 是文件内的隐式递增序号。 */
  private byte[] readFrame(FileChannel in, long offset, long limit) throws Exception {
    if (limit - offset < HEADER) throw new IOException("Incomplete segment frame");
    ByteBuffer header = ByteBuffer.allocate(HEADER);
    readFully(in, header, offset);
    header.flip();
    int n = header.getInt();
    byte[] hash = new byte[32];
    header.get(hash);
    if (n < 1 || n > maxRecordBytes || n > limit - offset - HEADER)
      throw new IOException("Invalid segment length");
    ByteBuffer body = ByteBuffer.allocate(n);
    readFully(in, body, offset + HEADER);
    if (!Arrays.equals(hash, MessageDigest.getInstance("SHA-256").digest(body.array())))
      throw new IOException("Segment checksum mismatch");
    return body.array();
  }
  /** 有界定位读取，短读或 EOF 不能当作完整事件。 */
  private static void readFully(FileChannel in, ByteBuffer target, long offset) throws IOException {
    while (target.hasRemaining()) {
      int n = in.read(target, offset);
      if (n <= 0) throw new IOException("Incomplete file");
      offset += n;
    }
  }
  /** 读取 8 字节位置 + 32 字节摘要；损坏时回退从头重发，绝不猜测向前跳过。 */
  private long readCheckpoint(Segment s) throws Exception {
    Path p = directory.resolve(s.base + ".ack");
    if (!Files.exists(p)) return 0;
    try {
      if (Files.isSymbolicLink(p) || Files.size(p) != 40) throw new IOException();
      byte[] raw = Files.readAllBytes(p);
      byte[] pos = Arrays.copyOf(raw, 8);
      long n = ByteBuffer.wrap(pos).getLong();
      if (n < 0
          || n > s.size
          || !Arrays.equals(
              Arrays.copyOfRange(raw, 8, 40), MessageDigest.getInstance("SHA-256").digest(pos)))
        throw new IOException();
      return n;
    } catch (Exception e) {
      metrics.fileIoErrors.incrementAndGet();
      return 0;
    }
  }
  /** 每批或每秒保存确认位置；临时文件同步、原子替换、目录同步后才算持久化。 */
  private void checkpoint(Segment s) throws Exception {
    if (s.ack == s.savedAck) return;
    byte[] pos = ByteBuffer.allocate(8).putLong(s.ack).array();
    byte[] raw =
        ByteBuffer.allocate(40)
            .put(pos)
            .put(MessageDigest.getInstance("SHA-256").digest(pos))
            .array();
    Path tmp = directory.resolve(s.base + ".acktmp");
    Files.deleteIfExists(tmp);
    writeSynced(tmp, raw);
    Files.move(
        tmp,
        directory.resolve(s.base + ".ack"),
        StandardCopyOption.ATOMIC_MOVE,
        StandardCopyOption.REPLACE_EXISTING);
    syncDirectory();
    s.savedAck = s.ack;
    s.checkpointCount = 0;
    s.checkpointAt = System.nanoTime();
  }
  /** 只回收全部确认的封口段；先持久化确认，再删数据，再删确认文件，各阶段均可崩溃恢复。 */
  private void reclaim(Segment s) throws Exception {
    if (!storageHealthy) throw new IOException("Uncertain storage; restart required");
    checkpoint(s);
    Files.deleteIfExists(s.path);
    syncDirectory();
    Files.deleteIfExists(directory.resolve(s.base + ".ack"));
    syncDirectory();
    segments.remove(s);
    files--;
    bytes -= s.size;
    addScene(s.key, -s.size);
    updateUsage();
    notifyAll();
  }
  /** 失败仅延后本段，不越过本段失败事件；其他场景或分段继续调度。 */
  private void retry(Segment s) {
    s.due = System.nanoTime() + options.retryIntervalMs * 1000000L;
    metrics.fileRetries.incrementAndGet();
    schedule(s);
  }
  /** 不可读/损坏段整体保留为 bad；不能把坏记录之后的数据误判为已确认。 */
  private void quarantine(Segment s) {
    s.quarantined = true;
    try {
      if (s.channel != null) {
        s.channel.close();
        s.channel = null;
      }
      active.remove(s.key, s);
      dirty.remove(s);
      unflushed -= s.unsynced;
      s.unsynced = 0;
      Files.move(s.path, directory.resolve(s.base + ".bad"), StandardCopyOption.ATOMIC_MOVE);
      syncDirectory();
      segments.remove(s);
      metrics.filePending.addAndGet(-s.remaining);
      metrics.fileQuarantined.incrementAndGet();
    } catch (Exception e) {
      storageHealthy = false;
      metrics.fileIoErrors.incrementAndGet();
    }
    notifyAll();
  }
  /** 固定数量发送线程均退出后才关闭句柄并释放目录锁；超时关闭不能提前交出目录。 */
  private void coordinate() {
    List<Thread> senders = new ArrayList<>();
    try {
      for (int i = 0; i < options.sendWorkers; i++) {
        Thread t = new Thread(() -> drain(), "reconcile-segment-send-" + i);
        t.setDaemon(true);
        t.start();
        senders.add(t);
      }
      for (Thread t : senders) t.join();
    } catch (InterruptedException e) {
      // 协调线程不由 close 中断；若外部中断，仍必须等待全部发送者退出。
      synchronized (this) {
        stopped = true;
        notifyAll();
      }
    } finally {
      synchronized (this) {
        stopped = true;
        notifyAll();
      }
      senders.add(flusher);
      boolean interrupted = false;
      for (Thread t : senders) {
        while (t.isAlive()) {
          try {
            t.join();
          } catch (InterruptedException e) {
            interrupted = true;
          }
        }
      }
      synchronized (this) {
        for (Segment s : segments)
          if (s.channel != null)
            try {
              s.channel.close();
            } catch (IOException ignored) {
            }
      }
      release();
      if (interrupted) Thread.currentThread().interrupt();
    }
  }
  /** 每次轮转读取一个有界批次；同段独占，网络在锁外，按逐条回执推进连续位置。 */
  private void drain() {
    try {
      while (true) {
        Segment s = null;
        List<EvidenceEvent> events = new ArrayList<>();
        List<Integer> lengths = new ArrayList<>();
        synchronized (this) {
          if (stopped) return;
          if (!storageHealthy) {
            wait(20);
            continue;
          }
          int attempts = ready.size();
          while (attempts-- > 0) {
            Segment candidate = ready.removeFirst();
            candidate.queued = false;
            if (candidate.due > System.nanoTime()) {
              schedule(candidate);
              continue;
            }
            s = candidate;
            break;
          }
          if (s == null) {
            wait(20);
            continue;
          }
          if (s.sealed && s.ack == s.committed) {
            try {
              reclaim(s);
            } catch (Exception e) {
              metrics.fileIoErrors.incrementAndGet();
              retry(s);
            }
            continue;
          }
          try (FileChannel in = FileChannel.open(s.path, StandardOpenOption.READ)) {
            long offset = s.ack;
            int bodyBytes = 0;
            int limit = options.batchEnabled ? options.batchMaxRecords : 1;
            while (offset < s.committed && events.size() < limit) {
              byte[] body = readFrame(in, offset, s.committed);
              if (!events.isEmpty() && bodyBytes + body.length > options.batchMaxBytes) break;
              EvidenceEvent event =
                  Json.read(new String(body, StandardCharsets.UTF_8), EvidenceEvent.class);
              if (event == null || event.eventId == null) throw new IOException("Missing event id");
              events.add(event);
              lengths.add(HEADER + body.length);
              bodyBytes += body.length;
              offset += HEADER + body.length;
            }
            s.sending = true;
          } catch (Exception e) {
            metrics.fileIoErrors.incrementAndGet();
            quarantine(s);
            continue;
          }
        }
        int confirmed = 0;
        try {
          confirmed = sender.sendBatch(events);
          if (confirmed < 0 || confirmed > events.size()) confirmed = 0;
        } catch (RuntimeException ignored) {
        }
        synchronized (this) {
          s.sending = false;
          if (!storageHealthy) continue; // 追加可能留下未计入长度的尾部，不能继续回收。
          if (confirmed > 0) {
            for (int i = 0; i < confirmed; i++) s.ack += lengths.get(i);
            s.remaining -= confirmed;
            s.checkpointCount += confirmed;
            metrics.filePending.addAndGet(-confirmed);
            metrics.fileAcknowledged.addAndGet(confirmed);
            try {
              if (s.sealed && s.ack == s.committed) {
                reclaim(s);
                continue;
              }
              if (s.checkpointCount >= options.checkpointRecords
                  || System.nanoTime() - s.checkpointAt >= options.checkpointIntervalMs * 1000000L)
                checkpoint(s);
              if (confirmed < events.size()) retry(s);
              else {
                s.due = 0;
                schedule(s);
              }
            } catch (Exception e) {
              metrics.fileIoErrors.incrementAndGet();
              retry(s);
            }
          } else retry(s);
        }
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } finally {
      synchronized (this) {
        stopped = true;
        notifyAll();
      }
    }
  }
  /** 等待期间主动封口低流量段；bad 永远使结果为 false，不把隔离当清空。 */
  public synchronized boolean flush(long timeoutMs) {
    try {
      for (Segment s : new ArrayList<Segment>(active.values())) seal(s);
      long end = System.nanoTime() + timeoutMs * 1000000L;
      while (files > 0 && !stopped) {
        long left = end - System.nanoTime();
        if (left <= 0) return false;
        wait(Math.max(1, left / 1000000L));
      }
      return files == 0;
    } catch (Exception e) {
      metrics.fileIoErrors.incrementAndGet();
      return false;
    }
  }
  /** 关闭前刷盘并封口，不强制发完积压；发送线程完全退出后才释放目录锁。 */
  public void close(long timeoutMs) {
    synchronized (this) {
      if (!stopped) {
        try {
          for (Segment s : new ArrayList<Segment>(active.values())) seal(s);
        } catch (Exception e) {
          metrics.fileIoErrors.incrementAndGet();
          storageHealthy = false;
        }
        stopped = true;
        notifyAll();
      }
    }
    try {
      worker.join(Math.max(1, timeoutMs));
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
  /** AutoCloseable 默认等待五秒，不删除未确认文件。 */
  public void close() {
    close(5000);
  }
  /** 新文件写满并同步，权限只允许当前账户访问。 */
  private void writeSynced(Path path, byte[] data) throws IOException {
    Set<OpenOption> open =
        new HashSet<OpenOption>(
            Arrays.<OpenOption>asList(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE));
    try (FileChannel channel =
        FileChannel.open(
            path,
            open,
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))) {
      ByteBuffer buffer = ByteBuffer.wrap(data);
      while (buffer.hasRemaining()) channel.write(buffer);
      channel.force(true);
    }
  }

  /** 同步目录项的创建、改名或删除，配合正文同步完成本地持久接收/回收。 原子 rename 与持久化不是同一个概念，不能只改名就返回落盘成功。 */
  private void syncDirectory() throws IOException {
    try (FileChannel channel = FileChannel.open(directory, StandardOpenOption.READ)) {
      channel.force(true);
    }
  }

  /** 发布当前占用量 gauge，不累加历史写入字节；已确认删除的文件回收占用，隔离文件不回收。 */
  private void updateUsage() {
    metrics.fileBufferedBytes.set(bytes);
    metrics.fileRetainedFiles.set(files);
  }

  /** 释放目录锁；只在初始化失败或所有后台线程均退出后调用。 */
  private void release() {
    try {
      if (lock != null) lock.release();
    } catch (IOException ignored) {
    }
    try {
      if (lockChannel != null) lockChannel.close();
    } catch (IOException ignored) {
    } finally {
      if (ownedPath != null) LOCAL_OWNERS.remove(ownedPath);
    }
  }
}
