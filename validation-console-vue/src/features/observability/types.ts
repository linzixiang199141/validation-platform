/** 查询维度。时间为毫秒，创建时间窗左闭右开；后端独立执行权限校验。 */
export interface Query {
  /** 对账归属应用，必填。 */ appId: string;
  /** 对账场景，必填。 */ sceneId: string;
  /** 实例创建时间下界。 */ fromAt: number;
  /** 实例创建时间上界。 */ toAt: number;
  /** 精确匹配规则计划。 */ planId?: string;
  /** 精确匹配采集阶段。 */ stage?: string;
  /** 精确匹配业务关联键。 */ matchKey?: string;
  /** 当前实例状态。 */ status?: string;
  /** 人工处理状态。 */ resolution?: string;
  /** 仅展示曾产生异常记录的实例。 */ findingsOnly?: boolean;
  /** 异常规则标识。 */ checkId?: string;
  /** 异常原因码。 */ reasonCode?: string;
  /** 只筛选未提供原因码的规则。 */ reasonCodeMissing?: boolean;
  /** 规则异常状态。 */ checkStatus?: string;
  /** 单页条数。 */ limit: number;
  /** 上一页末行创建时间。 */ beforeCreatedAt?: number | null;
  /** 上一页末行实例标识。 */ beforeCaseId?: string | null;
}
/** 实例摘要，不携带采集 JSON 大字段。 */
export interface CaseRow {
  /** 唯一实例标识。 */ caseId: string;
  /** 对账归属应用。 */ appId: string;
  /** 接入场景。 */ sceneId: string;
  /** 不可变规则计划。 */ planId: string;
  /** 运行标识。 */ runId: string;
  /** 数据阶段。 */ stage: string;
  /** 业务关联键。 */ matchKey: string;
  /** 单边、双边或观察。 */ validationType: string;
  /** 实例当前结果。 */ status: string;
  /** 创建时间。 */ createdAt: number;
  /** 实例更新时间。 */ updatedAt: number;
  /** 数据齐备截止时间。 */ deadlineAt: number;
  /** 人工处理状态，未产生异常为 null。 */ resolution: string | null;
  /** 最后处理者。 */ owner: string | null;
}
/** 有界列表响应；空游标表示无后续页。 */
export interface Page {
  /** 当前页实例。 */ rows: CaseRow[];
  /** 下一页二元游标的时间。 */ beforeCreatedAt: number | null;
  /** 下一页二元游标的标识。 */ beforeCaseId: string | null;
}
/** 保存到平台的逐条规则执行结果。 */
export interface CheckResult {
  /** 计划内规则标识。 */ checkId: string;
  /** 规则状态。 */ status: string;
  /** 可为空的原因码。 */ reasonCode?: string;
  /** 只筛选未提供原因码的规则。 */ reasonCodeMissing?: boolean;
  /** 执行说明。 */ message?: string;
  /** 规则计算得到的预期值，未上报时为空。 */ expected?: unknown;
  /** 采集数据提取的实际值。 */ actual?: unknown;
  /** 补充诊断上下文。 */ evidence?: unknown;
}
/** 详情只声明页面需要的协议字段，完整规则和证据仍由 JSON 展示。 */
export interface Detail {
  /** 实例元信息。 */ summary: CaseRow;
  /** 完整查询模型中的采集与任务。 */ instance: {
    /** 0为在线；非0为归档时间，详情已由服务端回读。 */ archivedAt?: number;
    /** 冻结的规则计划。 */ plan: {
      sources: Record<string, string>;
      checks: Array<{
        checkId: string;
        required: boolean;
        [key: string]: unknown;
      }>;
      [key: string]: unknown;
    };
    /** 按 side 分组的证据快照。 */ results: Record<
      string,
      {
        input?: unknown;
        result?: unknown;
        evidence?: unknown;
        executionError?: unknown;
        observedAt: number;
        side: string;
        eventId: string;
      }
    >;
    /** 任务及报告。 */ tasks: Record<
      string,
      {
        status: string;
        task: { taskId: string; executorRef: string; deadlineAt: number };
        report?: { checks: CheckResult[] } | null;
      }
    >;
  };
  /** 当前人工处理及追加历史，允许为空。 */ finding: {
    status: string;
    resolution: string;
    owner?: string;
    note?: string;
    verifiedCaseId?: string;
    history: string[];
    updatedAt: number;
  } | null;
  /** 服务端计算的操作权限，提交时仍会重新鉴权。 */ canHandle: boolean;
}
/** 规则异常分组，可下钻至实例列表。 */
export interface FailureGroup {
  /** 不同计划的同名规则分开计数。 */ planId: string;
  /** 计划内规则标识。 */ checkId: string;
  /** 原因码。 */ reasonCode: string | null;
  /** 规则异常状态。 */ status: string;
  /** 必选规则才直接参与最终判定。 */ required: boolean;
  /** 异常规则记录数。 */ checks: number;
  /** 去重实例数。 */ cases: number;
}
/** 按创建时间分段的当前结果。 */
export interface Bucket {
  /** 左闭时间。 */ fromAt: number;
  /** 右开时间。 */ toAt: number;
  /** 该段创建的实例数。 */ total: number;
  /** 当前状态分布。 */ statuses: Record<string, number>;
}
/** 看板与异常分析共享的精确统计响应。 */
export interface Overview {
  /** 平台读取快照时间。 */ generatedAt: number;
  /** 统计窗口起点。 */ fromAt: number;
  /** 统计窗口终点。 */ toAt: number;
  /** 去重实例数量。 */ total: number;
  /** 当前状态分布。 */ statuses: Record<string, number>;
  /** 校验类型分布。 */ validationTypes: Record<string, number>;
  /** 人工处理状态分布。 */ resolutions: Record<string, number>;
  /** MATCH/PASS/DIFF 合计。 */ compared: number;
  /** DIFF/compared；无有效样本时为 null。 */ differenceRate: number | null;
  /** 创建时间分段。 */ buckets: Bucket[];
  /** 异常规则影响排行。 */ failures: FailureGroup[];
}
/** 人工处理命令，FIXED 必须提供同业务键且通过的另一个实例。 */
export interface Handling {
  /** 被处理的实例标识。 */ caseId: string;
  /** OPEN/EXPECTED/FIXED/IGNORED。 */ resolution: string;
  /** 必填的处理说明。 */ note: string;
  /** 验证修复的另一个通过实例。 */ verifiedCaseId?: string;
}
/** 三个运行结果入口，共享一组筛选条件。 */
export type Section = "results" | "analysis" | "dashboard";
