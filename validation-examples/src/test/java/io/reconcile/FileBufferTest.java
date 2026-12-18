package io.reconcile;

import static org.junit.Assert.*;

import io.reconcile.api.model.Models.*;
import io.reconcile.api.support.Json;
import io.reconcile.api.transport.EvidenceTransport;
import io.reconcile.sdk.buffer.*;
import io.reconcile.sdk.capture.*;
import io.reconcile.spring.config.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import org.springframework.core.io.ByteArrayResource;

/** 用真实本地文件、故障通道与子进程崩溃验证持久化边界，不依赖外部数据库或 MQ。 */
public class FileBufferTest {
  /** 每个测试独享磁盘目录，清理只作用于 JUnit 临时文件。 */
  @Rule public TemporaryFolder temporary = new TemporaryFolder();
  /** 创建有限额度与短重试间隔配置。 */
  private DeliveryOptions options(Path dir) {
    DeliveryOptions o = new DeliveryOptions();
    o.sendAttempts = 1;
    o.sendTimeoutMs = 200;
    o.shutdownTimeoutMs = 2000;
    o.fileBuffer.enabled = true;
    o.fileBuffer.directory = dir.toString();
    o.fileBuffer.queueIdentity = "local.platform.tenant.trade.instance1";
    o.fileBuffer.minFreeBytes = 0;
    o.fileBuffer.retryIntervalMs = 100;
    o.fileBuffer.segmentRollIntervalMs = 100;
    return o;
  }
  /** 业务事件固定 ID、观测时间和嵌套结果。 */
  private static EvidenceEvent event(String id) {
    EvidenceEvent e = new EvidenceEvent();
    e.eventId = id;
    e.appId = "trade";
    e.sceneId = "LIMIT_CHECK";
    e.planId = "limit";
    e.runId = "run";
    e.side = "CANDIDATE";
    e.stage = "CALCULATION";
    e.matchKey = "request1";
    e.observedAt = 1796810400000L;
    e.result = Json.tree(Collections.singletonMap("used", 2));
    return e;
  }
  /** 有界等待后台状态，失败时不无限阻塞测试。 */
  private void until(BooleanSupplier state) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    while (!state.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(10);
    assertTrue("background state not reached", state.getAsBoolean());
  }
  /** 提供永久不可达通道，测试不会访问真实网络。 */
  private EvidenceTransport unavailable() {
    return e -> {
      throw new IOException("offline");
    };
  }
  /** 网络故障后重启恢复，内存对象修改不能改变文件里的 ID、时间或业务结果。 */
  @Test
  public void recoveryAndFrozenEvidence() throws Exception {
    Path dir = temporary.newFolder().toPath();
    DeliveryOptions o = options(dir);
    DeliveryMetrics m = new DeliveryMetrics();
    EvidenceEvent original = event("frozen");
    try (AsyncEvidencePublisher p = new AsyncEvidencePublisher(unavailable(), o, m)) {
      assertTrue(p.publish(original));
      original.result = Json.tree(999);
      until(() -> m.fileRetries.get() > 0);
      assertEquals(1, m.filePersisted.get());
      assertEquals(1, m.fileRetainedFiles.get());
    }
    AtomicReference<EvidenceEvent> sent = new AtomicReference<EvidenceEvent>();
    DeliveryMetrics recovered = new DeliveryMetrics();
    try (AsyncEvidencePublisher p =
        new AsyncEvidencePublisher(
            e -> {
              sent.set(e);
              return new Receipt("case", "ACCEPTED");
            },
            o,
            recovered)) {
      until(() -> recovered.fileRetainedFiles.get() == 0);
      assertEquals("frozen", sent.get().eventId);
      assertEquals(1796810400000L, sent.get().observedAt);
      assertEquals(2, sent.get().result.get("used").asInt());
      assertEquals(0, recovered.fileBufferedBytes.get());
      assertEquals(1, recovered.fileRecovered.get());
    }
  }
  /** 配额和最小空闲阈值拒绝新文件，绝不删除已接收文件。 */
  @Test
  public void quotaAndDiskReserve() throws Exception {
    DeliveryOptions o = options(temporary.newFolder().toPath());
    o.fileBuffer.maxFiles = 1;
    DeliveryMetrics m = new DeliveryMetrics();
    try (AsyncEvidencePublisher p = new AsyncEvidencePublisher(unavailable(), o, m)) {
      assertTrue(p.publish(event("one")));
      Thread.sleep(150);
      assertFalse(p.publish(event("two")));
      assertEquals(1, m.fileRejected.get());
      assertEquals(1, m.fileRetainedFiles.get());
    }
    o = options(temporary.newFolder().toPath());
    o.fileBuffer.minFreeBytes = Long.MAX_VALUE;
    try (AsyncEvidencePublisher p =
        new AsyncEvidencePublisher(unavailable(), o, new DeliveryMetrics())) {
      assertFalse(p.publish(event("lowdisk")));
      assertEquals(0, p.metrics.fileRetainedFiles.get());
    }
  }
  /** DIRECT_SEND 始终异步；即使内存溢出策略是 CALLER_RUNS，也不在业务线程跑网络。 */
  @Test
  public void directFallbackIsBoundedAndAsynchronous() throws Exception {
    DeliveryOptions o = options(temporary.newFolder().toPath());
    o.fileBuffer.minFreeBytes = Long.MAX_VALUE;
    o.fileBuffer.overflowPolicy = FileBufferOptions.OverflowPolicy.DIRECT_SEND;
    o.overflowPolicy = DeliveryOptions.OverflowPolicy.CALLER_RUNS;
    CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
    DeliveryMetrics m = new DeliveryMetrics();
    try (AsyncEvidencePublisher p =
        new AsyncEvidencePublisher(
            e -> {
              entered.countDown();
              release.await();
              return new Receipt("case", "ACCEPTED");
            },
            o,
            m)) {
      assertTrue(p.publish(event("direct")));
      assertTrue(entered.await(1, TimeUnit.SECONDS));
      assertEquals(1, m.fileDirectQueued.get());
      assertEquals(0, m.filePersisted.get());
      assertEquals(0, m.callerRuns.get());
      release.countDown();
      until(() -> m.delivered.get() == 1);
    } finally {
      release.countDown();
    }
  }
  /** 同一目录不能双开，更换目标身份必须明确失败。 */
  @Test
  public void directoryOwnershipAndIdentity() throws Exception {
    DeliveryOptions o = options(temporary.newFolder().toPath());
    try (AsyncEvidencePublisher first =
        new AsyncEvidencePublisher(unavailable(), o, new DeliveryMetrics())) {
      try {
        new AsyncEvidencePublisher(unavailable(), o, new DeliveryMetrics());
        fail("must lock");
      } catch (IllegalArgumentException expected) {
      }
      Process probe =
          new ProcessBuilder(
                  System.getProperty("java.home") + "/bin/java",
                  "-cp",
                  System.getProperty("java.class.path"),
                  LockProbe.class.getName(),
                  o.fileBuffer.directory)
              .inheritIO()
              .start();
      assertTrue(probe.waitFor(10, TimeUnit.SECONDS));
      assertEquals(0, probe.exitValue());
    }
    o.fileBuffer.queueIdentity = "other.environment";
    try {
      new AsyncEvidencePublisher(unavailable(), o, new DeliveryMetrics());
      fail("must reject identity");
    } catch (IllegalArgumentException expected) {
    }
  }
  /** 截断的文件隔离保留并计入配额，健康文件仍可上报。 */
  @Test
  public void corruptedAndIncompleteFilesAreRetained() throws Exception {
    Path dir = temporary.newFolder().toPath();
    DeliveryOptions o = options(dir);
    try (AsyncEvidencePublisher p =
        new AsyncEvidencePublisher(unavailable(), o, new DeliveryMetrics())) {
      assertTrue(p.publish(event("bad")));
    }
    try (DirectoryStream<Path> paths = Files.newDirectoryStream(dir, "*.sealed")) {
      for (Path file : paths) Files.write(file, new byte[] {1, 2, 3});
    }
    Files.write(
        dir.resolve(
            String.join("", Collections.nCopies(64, "0")) + "-" + UUID.randomUUID() + ".bad"),
        new byte[] {4});
    DeliveryMetrics m = new DeliveryMetrics();
    try (AsyncEvidencePublisher p =
        new AsyncEvidencePublisher(e -> new Receipt("case", "ACCEPTED"), o, m)) {
      until(() -> m.fileQuarantined.get() == 2);
      assertTrue(p.publish(event("healthy")));
      until(() -> m.fileAcknowledged.get() == 1 && m.fileRetainedFiles.get() == 2);
      assertEquals(2, m.fileRetainedFiles.get());
      assertEquals(4, m.fileBufferedBytes.get());
      assertEquals(0, m.filePending.get());
    }
  }
  /** 单条永久协议拒绝不会阻塞其他数据，坏回执也不会删除文件。 */
  @Test
  public void rejectionDoesNotStarveHealthyRecord() throws Exception {
    DeliveryOptions o = options(temporary.newFolder().toPath());
    DeliveryMetrics m = new DeliveryMetrics();
    try (AsyncEvidencePublisher p =
        new AsyncEvidencePublisher(
            e -> {
              if (e.eventId.equals("poison"))
                throw new io.reconcile.api.exception.ProtocolException(400, "invalid");
              if (e.eventId.equals("emptyReceipt")) return new Receipt("", "ACCEPTED");
              return new Receipt("case", "DUPLICATE");
            },
            o,
            m)) {
      assertTrue(p.publish(event("poison")));
      Thread.sleep(150);
      assertTrue(p.publish(event("emptyReceipt")));
      Thread.sleep(150);
      assertTrue(p.publish(event("healthy")));
      until(() -> m.fileAcknowledged.get() == 1 && m.fileRetainedFiles.get() == 2);
      assertEquals(2, m.fileRetainedFiles.get());
    }
  }
  /** JSON 装配路径与普通 Spring/Boot 共享，参数克隆不能共享可变 fileBuffer。 */
  @Test
  public void springOptionsAndValidation() throws Exception {
    DeliveryOptions o = options(temporary.newFolder().toPath());
    CollectionOptions loaded =
        CollectionOptionsLoader.load(new ByteArrayResource(Json.write(o).getBytes("UTF-8")));
    assertTrue(loaded.fileBuffer.enabled);
    assertEquals(o.fileBuffer.directory, loaded.fileBuffer.directory);
    DeliveryOptions copy = loaded.snapshot();
    loaded.fileBuffer.maxFiles = 3;
    assertEquals(10000, copy.fileBuffer.maxFiles);
    loaded.deliveryMode = DeliveryOptions.DeliveryMode.SYNC;
    try {
      loaded.validate();
      fail("sync and file must conflict");
    } catch (IllegalArgumentException expected) {
    }
  }
  /** 普通 Spring XML 用同一配置创建采集器，文件模式不要求业务数据源。 */
  @Test
  public void classicSpringXmlFileMode() throws Exception {
    org.springframework.context.support.GenericApplicationContext ctx =
        new org.springframework.context.support.GenericApplicationContext();
    CollectionOptions o =
        CollectionOptionsLoader.load(
            new ByteArrayResource(
                Json.write(options(temporary.newFolder().toPath())).getBytes("UTF-8")));
    ctx.getBeanFactory().registerSingleton("collectionOptions", o);
    ctx.getBeanFactory().registerSingleton("evidenceTransport", unavailable());
    new org.springframework.beans.factory.xml.XmlBeanDefinitionReader(ctx)
        .loadBeanDefinitions("classpath:META-INF/reconcile/collection.xml");
    ctx.refresh();
    try {
      assertTrue(ctx.getBeansOfType(javax.sql.DataSource.class).isEmpty());
      assertTrue(ctx.getBean(AsyncEvidencePublisher.class).publish(event("xml")));
      assertEquals(1, ctx.getBean(DeliveryMetrics.class).filePersisted.get());
    } finally {
      ctx.close();
    }
  }

  /** Boot 工厂接收宿主注入的部署配置，不用静态全局目录。 */
  @org.springframework.context.annotation.Configuration
  @org.springframework.boot.autoconfigure.EnableAutoConfiguration(
      exclude = {org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration.class})
  public static class FileBootApplication {
    /** 模拟离线通道，确保容器关闭后仍有可恢复文件。 */
    @org.springframework.context.annotation.Bean
    public EvidenceTransport evidenceTransport() {
      return e -> {
        throw new IOException("offline");
      };
    }
  }

  /** Boot 自动装配复用 CollectionOptions，不创建另一套持久队列。 */
  @Test
  public void bootAutoConfigurationFileMode() throws Exception {
    final CollectionOptions o =
        CollectionOptionsLoader.load(
            new ByteArrayResource(
                Json.write(options(temporary.newFolder().toPath())).getBytes("UTF-8")));
    try (org.springframework.context.ConfigurableApplicationContext ctx =
        new org.springframework.boot.builder.SpringApplicationBuilder(FileBootApplication.class)
            .web(org.springframework.boot.WebApplicationType.NONE)
            .initializers(
                new org.springframework.context.ApplicationContextInitializer<
                    org.springframework.context.ConfigurableApplicationContext>() {
                  /** 宿主在自动装配前提供已合并好的本地选项。 */
                  public void initialize(
                      org.springframework.context.ConfigurableApplicationContext c) {
                    c.getBeanFactory().registerSingleton("collectionOptions", o);
                  }
                })
            .run("--reconcile.enabled=true", "--spring.main.banner-mode=off")) {
      assertEquals(1, ctx.getBeansOfType(AsyncEvidencePublisher.class).size());
      assertTrue(ctx.getBeansOfType(javax.sql.DataSource.class).isEmpty());
      assertTrue(ctx.getBean(AsyncEvidencePublisher.class).publish(event("boot")));
      assertEquals(1, ctx.getBean(DeliveryMetrics.class).filePersisted.get());
    }
  }

  /** 子进程在真实落盘后直接 halt，验证不依赖 shutdown hook 的恢复。 */
  public static class CrashWriter {
    /** 写入并立刻退出；故障 transport 不会确认文件。 */
    public static void main(String[] args) throws Exception {
      DeliveryOptions o = new DeliveryOptions();
      o.fileBuffer.enabled = true;
      o.fileBuffer.directory = args[0];
      o.fileBuffer.queueIdentity = "crash";
      o.fileBuffer.minFreeBytes = 0;
      AsyncEvidencePublisher p =
          new AsyncEvidencePublisher(
              e -> {
                throw new IOException("offline");
              },
              o,
              new DeliveryMetrics());
      Runtime.getRuntime().halt(p.publish(event("crash-event")) ? 0 : 2);
    }
  }
  /** 硬退出后再次启动能恢复原事件，而不是只覆盖优雅关闭。 */
  @Test
  public void processCrashRecovery() throws Exception {
    Path dir = temporary.newFolder().toPath();
    Process child =
        new ProcessBuilder(
                System.getProperty("java.home") + "/bin/java",
                "-cp",
                System.getProperty("java.class.path"),
                CrashWriter.class.getName(),
                dir.toString())
            .inheritIO()
            .start();
    assertTrue(child.waitFor(10, TimeUnit.SECONDS));
    assertEquals(0, child.exitValue());
    DeliveryOptions o = options(dir);
    o.fileBuffer.queueIdentity = "crash";
    DeliveryMetrics m = new DeliveryMetrics();
    try (AsyncEvidencePublisher p =
        new AsyncEvidencePublisher(e -> new Receipt("case", "ACCEPTED"), o, m)) {
      until(() -> m.fileAcknowledged.get() == 1);
      assertEquals(1, m.fileRecovered.get());
    }
  }
  /** 并发写入不能越过配额，也不能丢失已确认持久接收的文件。 */
  @Test
  public void concurrentAppendRespectsQuota() throws Exception {
    DeliveryOptions o = options(temporary.newFolder().toPath());
    o.fileBuffer.maxFiles = 10;
    o.fileBuffer.maxBytes = 4096;
    final AtomicInteger acceptedCount = new AtomicInteger();
    DeliveryMetrics m = new DeliveryMetrics();
    ExecutorService callers = Executors.newFixedThreadPool(8);
    try (AsyncEvidencePublisher p = new AsyncEvidencePublisher(unavailable(), o, m)) {
      List<Future<Boolean>> results = new ArrayList<Future<Boolean>>();
      for (int i = 0; i < 50; i++) {
        final int n = i;
        results.add(callers.submit(() -> p.publish(event("concurrent" + n))));
      }
      int accepted = 0;
      for (Future<Boolean> result : results) if (result.get(5, TimeUnit.SECONDS)) accepted++;
      assertTrue(accepted > 1 && accepted < 50);
      acceptedCount.set(accepted);
      assertEquals(50 - accepted, m.fileRejected.get());
      assertTrue(m.fileBufferedBytes.get() <= 4096);
    } finally {
      callers.shutdownNow();
    }
    DeliveryMetrics restored = new DeliveryMetrics();
    try (AsyncEvidencePublisher p =
        new AsyncEvidencePublisher(e -> new Receipt("case", "ACCEPTED"), o, restored)) {
      until(() -> restored.fileAcknowledged.get() == acceptedCount.get());
      assertEquals(acceptedCount.get(), restored.fileRecovered.get());
    }
  }
  /** 跨进程尝试锁定，成功反而表示父进程互斥被破坏。 */
  public static class LockProbe {
    /** 只探测锁，不提交数据，也不删除父进程目录。 */
    public static void main(String[] args) throws Exception {
      try (java.nio.channels.FileChannel channel =
          java.nio.channels.FileChannel.open(
              java.nio.file.Paths.get(args[0], ".lock"), java.nio.file.StandardOpenOption.WRITE)) {
        java.nio.channels.FileLock acquired = channel.tryLock();
        if (acquired == null) System.exit(0);
        acquired.release();
        System.exit(2);
      }
    }
  }

  /** 同场景百条事件共用少量段，切割边界和整段确认后回收。 */
  @Test
  public void segmentRotationAndReclaim() throws Exception {
    Path dir = temporary.newFolder().toPath();
    DeliveryOptions o = options(dir);
    o.fileBuffer.segmentMaxBytes = 4096;
    DeliveryMetrics m = new DeliveryMetrics();
    ExecutorService callers = Executors.newFixedThreadPool(16);
    try (AsyncEvidencePublisher p = new AsyncEvidencePublisher(unavailable(), o, m)) {
      List<Future<Boolean>> futures = new ArrayList<>();
      for (int i = 0; i < 100; i++) {
        final int n = i;
        futures.add(callers.submit(() -> p.publish(event("batch" + n))));
      }
      for (Future<Boolean> f : futures) assertTrue(f.get(5, TimeUnit.SECONDS));
      assertTrue(m.fileRetainedFiles.get() > 1 && m.fileRetainedFiles.get() < 25);
      try (DirectoryStream<Path> paths = Files.newDirectoryStream(dir)) {
        for (Path path : paths)
          if (!path.getFileName().toString().startsWith(".")) assertTrue(Files.size(path) <= 4096);
      }
    } finally {
      callers.shutdownNow();
    }
    Set<String> seen = Collections.synchronizedSet(new HashSet<String>());
    DeliveryMetrics recovered = new DeliveryMetrics();
    try (AsyncEvidencePublisher p =
        new AsyncEvidencePublisher(
            e -> {
              seen.add(e.eventId);
              return new Receipt("case", "ACCEPTED");
            },
            o,
            recovered)) {
      until(() -> recovered.fileRetainedFiles.get() == 0);
      assertEquals(100, seen.size());
      assertEquals(0, recovered.fileBufferedBytes.get());
    }
    try (DirectoryStream<Path> paths = Files.newDirectoryStream(dir)) {
      for (Path path : paths) assertTrue(path.getFileName().toString().startsWith("."));
    }
  }
  /** 同段失败不能越过；持久确认位置让重启只重放剩余两条。 */
  @Test
  public void checkpointAndContiguousAcknowledgment() throws Exception {
    DeliveryOptions o = options(temporary.newFolder().toPath());
    o.fileBuffer.segmentRollIntervalMs = 60000;
    o.fileBuffer.checkpointRecords = 1;
    Set<String> seen = Collections.synchronizedSet(new HashSet<String>());
    DeliveryMetrics m = new DeliveryMetrics();
    try (AsyncEvidencePublisher p =
        new AsyncEvidencePublisher(
            e -> {
              seen.add(e.eventId);
              if (e.eventId.equals("second")) throw new IOException("offline");
              return new Receipt("case", "ACCEPTED");
            },
            o,
            m)) {
      assertTrue(p.publish(event("first")));
      assertTrue(p.publish(event("second")));
      assertTrue(p.publish(event("third")));
      until(() -> m.fileRetries.get() > 0);
      assertFalse(seen.contains("third"));
    }
    List<String> recovered = Collections.synchronizedList(new ArrayList<String>());
    DeliveryMetrics next = new DeliveryMetrics();
    try (AsyncEvidencePublisher p =
        new AsyncEvidencePublisher(
            e -> {
              recovered.add(e.eventId);
              return new Receipt("case", "ACCEPTED");
            },
            o,
            next)) {
      until(() -> next.fileRetainedFiles.get() == 0);
      assertEquals(Arrays.asList("second", "third"), recovered);
      assertEquals(2, next.fileRecovered.get());
    }
  }
  /** 不同租户同名场景必须独立，句柄上限触发旧活动段封口。 */
  @Test
  public void sceneIsolationAndHandleLimit() throws Exception {
    Path dir = temporary.newFolder().toPath();
    DeliveryOptions o = options(dir);
    o.fileBuffer.maxOpenFiles = 1;
    o.fileBuffer.segmentRollIntervalMs = 60000;
    DeliveryMetrics m = new DeliveryMetrics();
    try (AsyncEvidencePublisher p = new AsyncEvidencePublisher(unavailable(), o, m)) {
      for (String tenant : Arrays.asList("A", "B")) {
        EvidenceEvent e = event(tenant);
        e.tenantId = tenant;
        assertTrue(p.publish(e));
      }
      assertEquals(2, m.fileRetainedFiles.get());
      int active = 0;
      Set<String> keys = new HashSet<>();
      try (DirectoryStream<Path> paths = Files.newDirectoryStream(dir)) {
        for (Path path : paths) {
          String name = path.getFileName().toString();
          if (name.endsWith(".active")) active++;
          if (!name.startsWith(".")) keys.add(name.substring(0, 64));
        }
      }
      assertEquals(1, active);
      assertEquals(2, keys.size());
    }
  }
  /** 明确拒绝旧格式，不能默默丢掉原已接收事件。 */
  @Test
  public void legacyFormatIsNotSilentlyIgnored() throws Exception {
    Path dir = temporary.newFolder().toPath();
    DeliveryOptions o = options(dir);
    Files.write(
        dir.resolve(".identity"),
        ("reconcile-java-file-v1\n" + o.fileBuffer.queueIdentity).getBytes("UTF-8"));
    Path original = dir.resolve(UUID.randomUUID() + ".pending");
    Files.write(original, new byte[] {1, 2, 3});
    try {
      new AsyncEvidencePublisher(unavailable(), o, new DeliveryMetrics());
      fail("must reject legacy format");
    } catch (IllegalArgumentException expected) {
    }
    assertArrayEquals(new byte[] {1, 2, 3}, Files.readAllBytes(original));
  }
  /** 已有积压按小批次发送，部分失败只保存前缀，修复后从第一条失败记录继续。 */
  @Test
  public void nativeBatchPrefixAndRecovery() throws Exception {
    Path dir = temporary.newFolder().toPath();
    DeliveryOptions o = options(dir);
    o.fileBuffer.segmentRollIntervalMs = 60000;
    o.fileBuffer.checkpointRecords = 1;
    o.fileBuffer.retryIntervalMs = 3600000;
    try (AsyncEvidencePublisher p =
        new AsyncEvidencePublisher(unavailable(), o, new DeliveryMetrics())) {
      for (int i = 0; i < 8; i++) assertTrue(p.publish(event("batch-" + i)));
    }
    AtomicInteger calls = new AtomicInteger();
    io.reconcile.api.transport.BatchEvidenceTransport transport =
        new io.reconcile.api.transport.BatchEvidenceTransport() {
          public Receipt send(EvidenceEvent e) {
            throw new AssertionError("native batch expected");
          }

          public io.reconcile.api.transport.EvidenceBatch.Response sendBatch(
              io.reconcile.api.transport.EvidenceBatch.Request request) {
            calls.incrementAndGet();
            assertEquals(8, request.events.size());
            io.reconcile.api.transport.EvidenceBatch.Response response =
                new io.reconcile.api.transport.EvidenceBatch.Response();
            for (int i = 0; i < request.events.size(); i++) {
              io.reconcile.api.transport.EvidenceBatch.Item item =
                  new io.reconcile.api.transport.EvidenceBatch.Item();
              item.index = i;
              item.eventId = request.events.get(i).eventId;
              item.errorCode = i < 3 ? 0 : i == 3 ? 503 : 424;
              if (i < 3) item.receipt = new Receipt("case", "ACCEPTED");
              response.items.add(item);
            }
            return response;
          }
        };
    DeliveryMetrics m = new DeliveryMetrics();
    try (AsyncEvidencePublisher p = new AsyncEvidencePublisher(transport, o, m)) {
      until(() -> m.fileAcknowledged.get() == 3);
      assertEquals(5, m.filePending.get());
      assertEquals(1, m.fileRetainedFiles.get());
      assertEquals(1, calls.get());
    }
    List<String> received = Collections.synchronizedList(new ArrayList<>());
    DeliveryMetrics recovered = new DeliveryMetrics();
    try (AsyncEvidencePublisher p =
        new AsyncEvidencePublisher(
            e -> {
              received.add(e.eventId);
              return new Receipt("case", "DUPLICATE");
            },
            o,
            recovered)) {
      until(() -> recovered.fileRetainedFiles.get() == 0);
      assertEquals(Arrays.asList("batch-3", "batch-4", "batch-5", "batch-6", "batch-7"), received);
    }
  }

  /** 两个文件可同时发送，同一文件即使刷盘继续增加数据也不会并发发送。 */
  @Test
  public void boundedWorkersAndExclusiveSegment() throws Exception {
    Path dir = temporary.newFolder().toPath();
    DeliveryOptions o = options(dir);
    o.fileBuffer.segmentRollIntervalMs = 60000;
    o.fileBuffer.sendWorkers = 2;
    o.fileBuffer.batchMaxRecords = 2;
    try (AsyncEvidencePublisher p =
        new AsyncEvidencePublisher(unavailable(), o, new DeliveryMetrics())) {
      for (int i = 0; i < 12; i++) {
        EvidenceEvent e = event("parallel-" + i);
        e.sceneId = "scene" + (i % 3);
        assertTrue(p.publish(e));
      }
    }
    CountDownLatch entered = new CountDownLatch(2), release = new CountDownLatch(1);
    Set<String> inFlight = ConcurrentHashMap.newKeySet();
    AtomicInteger active = new AtomicInteger(), peak = new AtomicInteger();
    AtomicBoolean overlap = new AtomicBoolean();
    DeliveryMetrics metrics = new DeliveryMetrics();
    FileEvidenceBuffer.Sender sender =
        e -> {
          if (!inFlight.add(e.sceneId)) overlap.set(true);
          int n = active.incrementAndGet();
          peak.accumulateAndGet(n, Math::max);
          entered.countDown();
          try {
            release.await(3, TimeUnit.SECONDS);
          } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
          }
          active.decrementAndGet();
          inFlight.remove(e.sceneId);
          return true;
        };
    try (FileEvidenceBuffer buffer =
        new FileEvidenceBuffer(o.fileBuffer, 1024 * 1024, metrics, sender)) {
      assertTrue(entered.await(2, TimeUnit.SECONDS));
      assertEquals(2, peak.get());
      release.countDown();
      assertTrue(buffer.flush(3000));
      assertFalse(overlap.get());
    } finally {
      release.countDown();
    }
  }

  /** 缺失尾项、错序、缺失 index/errorCode 都不能把前面的成功回执当作可靠确认。 */
  @Test
  public void malformedBatchAcknowledgesNothing() {
    List<EvidenceEvent> events = Arrays.asList(event("same"), event("same"));
    String[] invalid = {
      "{\"items\":[{\"index\":0,\"eventId\":\"same\",\"errorCode\":0,\"receipt\":{\"id\":\"case\",\"status\":\"ACCEPTED\"}}]}",
      "{\"items\":[{\"eventId\":\"same\",\"errorCode\":0},{\"index\":1,\"eventId\":\"same\",\"errorCode\":424}]}",
      "{\"items\":[{\"index\":0,\"eventId\":\"same\"},{\"index\":1,\"eventId\":\"same\",\"errorCode\":424}]}"
    };
    for (String raw : invalid) {
      try {
        io.reconcile.api.transport.EvidenceBatch.confirmedPrefix(
            events, Json.read(raw, io.reconcile.api.transport.EvidenceBatch.Response.class));
        fail("bad receipt accepted");
      } catch (IllegalArgumentException expected) {
      }
    }
  }
}
