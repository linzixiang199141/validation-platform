package io.reconcile.store.archive;

import io.reconcile.api.support.Json;
import io.reconcile.store.Database;
import io.reconcile.store.entity.CaseRecord;
import java.nio.charset.StandardCharsets;

/** 统一详情/历史/幂等报告的归档回读入口，避免每个业务服务各自拼装冷热数据。 */
public final class ArchiveReader {
  /** 无状态工具类。 */
  private ArchiveReader() {}
  /** 在线实例返回空；冷实例必须完整校验后返回，读取失败绝不退回已清空字段。 */
  public static ArchivePayload read(Database db, CaseRecord row) {
    if (row == null || row.getArchivedAt() == 0) return null;
    ArchivePointer p = new ArchivePointer();
    p.key = row.getArchiveKey();
    p.offset = row.getArchiveOffset();
    p.length = row.getArchiveLength();
    p.digest = row.getArchiveDigest();
    byte[] bytes = db.archiveStorage().read(db.archiveNamespace(), p);
    if (bytes.length != p.length || !FileArchiveStorage.sha256(bytes).equals(p.digest))
      throw new IllegalStateException("Archive checksum mismatch");
    ArchivePayload payload =
        Json.read(new String(bytes, StandardCharsets.UTF_8), ArchivePayload.class);
    if (payload.format != 1
        || !row.getCaseId().equals(payload.caseId)
        || !db.archiveNamespace().equals(payload.namespace)
        || payload.evidence == null
        || payload.checks == null)
      throw new IllegalStateException("Archive identity/format mismatch");
    return payload;
  }
}
