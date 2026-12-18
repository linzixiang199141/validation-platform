package io.reconcile.store.archive;

import io.reconcile.store.entity.StorageRows.*;
import java.util.*;

/** 一次实例的不可变采集和报告快照；按批次存入归档段，规则及可查询摘要仍在数据库。 */
public final class ArchivePayload {
  /** 格式编号；读取不兼容格式时必须报错，不能用空数据冒充归档。 */
  public int format = 1;
  /** 可信数据库对应的归档命名空间，防止跨租户错误引用。 */
  public String namespace;
  /** 实例编号，与数据库指针共同校验。 */
  public String caseId;
  /** 按side排序的各侧完整采集快照。 */
  public List<EvidenceRow> evidence = new ArrayList<>();
  /** 按任务及规则顺序排列的完整检查结果。 */
  public List<CheckRow> checks = new ArrayList<>();
}
