package io.reconcile.store.archive;

import io.reconcile.api.support.Json;
import java.io.IOException;
import java.nio.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

/** 文件归档实现：每轮批次一个段，刷盘后原子封口；与SDK临时补传文件不同，禁止上传后自动删除。 */
public final class FileArchiveStorage implements ArchiveStorage {
  /** 归档根目录，生产必须使用持久共享存储并纳入备份，不得使用容器临时目录。 */
  private final Path root;
  /** 单实例回读上限，阻止损坏指针导致无限内存分配。 */
  private final int maxEntryBytes;
  /** 单段总字节上限。 */
  private final long maxBatchBytes;
  /** 固定部署参数；不在构造时创建目录，默认关闭归档也无文件副作用。 */
  public FileArchiveStorage(Path root, int maxEntryBytes, long maxBatchBytes) {
    if (maxEntryBytes < 1024 || maxBatchBytes < maxEntryBytes || maxBatchBytes > 1073741824L)
      throw new IllegalArgumentException("Invalid archive byte bounds");
    this.root = root.toAbsolutePath().normalize();
    this.maxEntryBytes = maxEntryBytes;
    this.maxBatchBytes = maxBatchBytes;
  }
  /** 将可信租户标识摘要为固定目录名，不接受请求指定路径。 */
  private String directory(String namespace) {
    if (namespace == null || namespace.isEmpty())
      throw new IllegalArgumentException("Namespace required");
    return Json.digest(namespace);
  }
  /** 校验输入总容量后按顺序写入，记录偏移；失败不返回任何可提交的指针。 */
  public List<ArchivePointer> writeBatch(String namespace, List<byte[]> entries) {
    if (entries.isEmpty() || entries.size() > 500)
      throw new IllegalArgumentException("Invalid archive batch");
    long total = 0;
    for (byte[] entry : entries) {
      if (entry.length < 1 || entry.length > maxEntryBytes)
        throw new IllegalArgumentException("Archive entry too large");
      total += entry.length + 1L;
    }
    if (total > maxBatchBytes) throw new IllegalArgumentException("Archive batch too large");
    String dir = directory(namespace);
    Path folder = root.resolve(dir);
    String id = UUID.randomUUID().toString();
    Path tmp = folder.resolve(id + ".partial"), sealed = folder.resolve(id + ".jsonl");
    List<ArchivePointer> result = new ArrayList<>();
    try {
      Files.createDirectories(folder);
      try (FileChannel out =
          FileChannel.open(tmp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
        for (byte[] entry : entries) {
          ArchivePointer p = new ArchivePointer();
          p.key = dir + "/" + id + ".jsonl";
          p.offset = out.position();
          p.length = entry.length;
          p.digest = sha256(entry);
          ByteBuffer b = ByteBuffer.wrap(entry);
          while (b.hasRemaining()) out.write(b);
          out.write(ByteBuffer.wrap(new byte[] {10}));
          result.add(p);
        }
        out.force(true);
      }
      Files.move(tmp, sealed, StandardCopyOption.ATOMIC_MOVE);
      // 目录项同样刷盘；不支持这一持久化契约的文件系统应使用其它ArchiveStorage实现。
      for (Path path = folder; path != null; path = path.getParent()) {
        try (FileChannel directory = FileChannel.open(path, StandardOpenOption.READ)) {
          directory.force(true);
        }
      }
      return result;
    } catch (IOException e) {
      throw new IllegalStateException("Archive segment not durably sealed", e);
    }
  }
  /** 精确范围读取，拒绝路径穿越、跨租户引用、越界和摘要不匹配。 */
  public byte[] read(String namespace, ArchivePointer p) {
    String dir = directory(namespace);
    if (p == null
        || p.key == null
        || !p.key.matches(dir + "/[0-9a-f-]{36}\\.jsonl")
        || p.offset < 0
        || p.length < 1
        || p.length > maxEntryBytes) throw new IllegalStateException("Invalid archive pointer");
    Path file = root.resolve(p.key);
    try (FileChannel in = FileChannel.open(file, StandardOpenOption.READ)) {
      if (p.offset > in.size() - p.length) throw new IOException("Truncated archive");
      ByteBuffer buffer = ByteBuffer.allocate(p.length);
      in.position(p.offset);
      while (buffer.hasRemaining())
        if (in.read(buffer) < 0) throw new IOException("Truncated archive");
      byte[] data = buffer.array();
      if (!sha256(data).equals(p.digest)) throw new IOException("Archive checksum mismatch");
      return data;
    } catch (IOException e) {
      throw new IllegalStateException("Archive unavailable or corrupt", e);
    }
  }
  /** 对实际写入字节做摘要，不依赖JSON字段排序。 */
  public static String sha256(byte[] data) {
    try {
      byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
      StringBuilder text = new StringBuilder();
      for (byte b : digest) text.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
      return text.toString();
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
