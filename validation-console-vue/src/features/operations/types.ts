/** 平台队列浏览条件；时间按下次执行时刻筛选，非实例创建时间。 */
export interface Query {
  /** 平台内部队列名称。 */ queue: string;
  /** PENDING、DEAD或DONE。 */ state: string;
  /** 左闭时间，Unix毫秒。 */ fromAt: number;
  /** 右开时间，最多31天。 */ toAt: number;
  /** 页大小，不请求总数。 */ limit: number;
  /** 二元游标时间。 */ afterAt?: number | null;
  /** 二元游标工作键。 */ afterId?: string | null;
}
/** 不包含原消息正文和租约凭据的任务摘要。 */
export interface Work {
  /** 原始工作键。 */ workId: string;
  /** 队列。 */ queue: string;
  /** 持久状态。 */ state: string;
  /** 下次执行时刻。 */ availableAt: number;
  /** 租约到期时刻，0为未持有。 */ leaseUntil: number;
  /** 本轮领取次数。 */ attempts: number;
  /** 错误类型简名。 */ lastError: string | null;
  /** 对账实例。 */ caseId: string | null;
  /** 规则任务。 */ taskId: string | null;
  /** 乐观并发摘要。 */ revision: string;
  /** 当前是否允许补投。 */ retryable: boolean;
  /** 禁止补投原因。 */ retryBlockedReason: string | null;
}
/** 时间加工作键的游标页。 */
export interface Page {
  /** 本页任务。 */ rows: Work[];
  /** 后续页游标时间。 */ afterAt: number | null;
  /** 后续页游标键。 */ afterId: string | null;
}
/** 人工操作审计。 */
export interface Audit {
  /** 幂等命令ID。 */ requestId: string;
  /** 目标工作键。 */ workId: string;
  /** 认证主体。 */ operator: string;
  /** 修复原因。 */ reason: string;
  /** 操作前状态。 */ beforeState: string;
  /** 操作前领取次数。 */ beforeAttempts: number;
  /** 操作前失败原因。 */ lastError: string | null;
  /** 操作时刻。 */ createdAt: number;
}
/** 元信息和最近操作历史。 */
export interface Detail {
  /** 元信息。 */ work: Work;
  /** 最近50条操作。 */ history: Audit[];
}
/** 保持原始正文不变的补投请求。 */
export interface Retry {
  /** 目标工作键。 */ workId: string;
  /** 超时重试必须复用。 */ requestId: string;
  /** 读取详情时的状态摘要。 */ expectedRevision: string;
  /** 操作原因。 */ reason: string;
}
/** 全部历史的倒序游标。 */
export interface HistoryQuery {
  /** 目标工作键。 */ workId: string;
  /** 上页末行时间。 */ beforeAt?: number;
  /** 上页末行命令。 */ beforeRequestId?: string;
}
