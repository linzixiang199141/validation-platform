package io.reconcile.api.model;

import java.util.*;

/** 平台内部任务运维协议；不传输原始证据、消息正文或租约凭据。 */
public final class WorkOperationsModels {
  /** 工具类不可实例化。 */
  private WorkOperationsModels() {}
  /** 按队列、状态与下次执行时间查询，避免扫描业务结果表。 */
  public static class Query {
    /** DISPATCH、DEADLINE、ROCKETMQ_OUTBOUND。 */
    public String queue;
    /** PENDING、DEAD、DONE；默认只看死信。 */
    public String state = "DEAD";
    /** 下次执行时间左闭边界，Unix毫秒。 */
    public long fromAt;
    /** 下次执行时间右开边界，最大31天。 */
    public long toAt;
    /** 单页条数，1至100。 */
    public int limit = 50;
    /** 上页最后一项执行时间，必须与afterId一起使用。 */
    public Long afterAt;
    /** 上页最后一项工作键。 */
    public String afterId;
  }
  /** 列表摘要及详情共用的工作投影。 */
  public static class Work {
    /** 不变工作键，补投沿用。 */
    public String workId;
    /** 当前平台队列名称。 */
    public String queue;
    /** 数据库存储状态，执行中仍为PENDING。 */
    public String state;
    /** 下次允许领取的时间。 */
    public long availableAt;
    /** 当前租约截止时间；未过期时禁止人工操作。 */
    public long leaseUntil;
    /** 本轮实际领取次数；人工补投新开一轮，原次数保留在审计中。 */
    public int attempts;
    /** 最近失败类型，不包含业务正文。 */
    public String lastError;
    /** 关联对账实例，可以为空。 */
    public String caseId;
    /** 关联规则任务，可以为空。 */
    public String taskId;
    /** 服务端计算的状态摘要，补投必须带回以拒绝陈旧页面。 */
    public String revision;
    /** 当前是否允许人工补投；提交时仍会重新校验。 */
    public boolean retryable;
    /** 不允许补投的具体原因。 */
    public String retryBlockedReason;
  }
  /** 游标分页，不额外执行总数COUNT。 */
  public static class Page {
    /** 当前页任务。 */
    public List<Work> rows = new ArrayList<>();
    /** 下一页时间游标；没有后续页时为空。 */
    public Long afterAt;
    /** 下一页工作键游标。 */
    public String afterId;
  }
  /** 查看任务及最近补投记录。 */
  public static class Detail {
    /** 当前工作快照。 */
    public Work work;
    /** 最近50条人工操作；全部历史通过history入口分页。 */
    public List<Audit> history = new ArrayList<>();
  }
  /** 人工补投命令，不允许传入或修改消息正文。 */
  public static class Retry {
    /** 原工作键。 */
    public String workId;
    /** 客户端生成的唯一命令ID；网络超时核实后可用相同ID重试。 */
    public String requestId;
    /** 读取详情时得到的状态摘要。 */
    public String expectedRevision;
    /** 必填操作原因，最多500字符。 */
    public String reason;
  }
  /** 永久追加的补投审计；与工作恢复处于同一事务。 */
  public static class Audit {
    /** 命令幂等键。 */
    public String requestId;
    /** 原工作标识。 */
    public String workId;
    /** 操作主体，由服务端认证获得。 */
    public String operator;
    /** 人工填写的修复或补投原因。 */
    public String reason;
    /** 补投前状态。 */
    public String beforeState;
    /** 补投前该轮已执行次数。 */
    public int beforeAttempts;
    /** 补投前最后错误类型。 */
    public String lastError;
    /** 操作时间，Unix毫秒。 */
    public long createdAt;
  }
  /** 读取全部审计时使用时间与命令ID二元游标。 */
  public static class HistoryQuery {
    /** 查询的工作标识。 */
    public String workId;
    /** 上一页最后一条的时间；与beforeRequestId同时传入。 */
    public Long beforeAt;
    /** 上一页最后一条命令ID。 */
    public String beforeRequestId;
  }
}
