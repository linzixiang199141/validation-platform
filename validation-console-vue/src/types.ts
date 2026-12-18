/** 后端设计协议：TypeScript 字段与 DesignModels、ManagedDesignModels 对齐。 */
export type ValidationType =
  | "PAIR_COMPARE"
  | "SINGLE_VALIDATE"
  | "OBSERVE_ONLY";
export type RuleMode =
  | "FIELD_COMPARE"
  | "ASSERTION"
  | "AGGREGATE_COMPARE"
  | "COMPLETENESS";
export type ExecutorType =
  | "BUILTIN"
  | "SCRIPT"
  | "EXTENSION"
  | "RPC"
  | "REMOTE"
  | "ROCKETMQ";
export type SceneStatus = "DRAFT" | "ACTIVE" | "PAUSED" | "OFFLINE";
/** 业务样例和扩展参数保持 JSON 结构，不限定业务字段。 */
export type Json =
  | null
  | boolean
  | number
  | string
  | Json[]
  | { [key: string]: Json };
/** 声明式值表达式；额外键承载服务端扩展算子的参数。 */
export interface Expression {
  /** 取值节点使用的JSON Pointer，允许数组下标和转义路径。 */
  path?: string;
  /** CURRENT为当前集合项或顶层任务，ROOT为完整任务。 */
  scope?: string;
  /** 固定JSON值，金额及大整数采用字符串。 */
  literal?: Json;
  /** 表达式算子名称，由平台目录提供。 */
  op?: string;
  /** 按顺序排列的嵌套表达式操作数。 */
  args?: Expression[];
  /** 集合汇总算子名称，如COUNT、SUM、KEYED_SET。 */
  aggregate?: string;
  /** 被处理的集合来源表达式。 */
  source?: Expression;
  /** 输出字段名到取值表达式的映射。 */
  object?: Record<string, Expression>;
  /** 有序集合处理流水线，包含来源及各处理步骤。 */
  select?: {
    /** 被处理的集合来源表达式。 */
    source: Expression;
    steps: { operation: string; predicate?: Expression; value?: Expression }[];
  };
  /** 取值完成后的转换算子。 */
  transform?: string;
  [key: string]: unknown;
}
export interface RuleParams {
  /** 实际值或左侧数据的取值表达式。 */
  left?: Expression;
  /** 期望值或右侧数据的取值表达式。 */
  right?: Expression;
  /** 必须求得布尔true的校验表达式。 */
  assertion?: Expression;
  /** 可选适用条件，不成立时该项为SKIP。 */
  when?: Expression;
  /** 左右值比较算子，由平台实际目录选择。 */
  operator?: string;
  /** 完整性检查要求出现的数据侧。 */
  sides?: string[];
  /** 平台Lua脚本正文，由服务端隔离执行。 */
  script?: string;
  [key: string]: unknown;
}
/** 一条规则；执行方式通过 executorRef 引用场景执行器。 */
export interface Rule {
  /** 计划内唯一检查标识，与报告和样例预期对应。 */
  checkId: string;
  /** 规则业务语义，与执行器类型分开配置。 */
  mode: RuleMode;
  /** 场景内执行器引用或执行器自己的调用引用。 */
  executorRef: string;
  /** 平台内置或已部署扩展的实现标识。 */
  validatorId: string;
  /** 是否为必须满足的检查或必填参数。 */
  required: boolean;
  /** 规则参数和嵌套声明式表达式。 */
  params: RuleParams;
}
export interface Executor {
  /** 远程 RPC/兼容执行的受信服务地址，默认平台内置不填写。 */
  endpoint?: string;
  /** 执行方式或参数值类型。 */
  type: ExecutorType;
  /** 采集生产者或执行者认证身份。 */
  principal: string;
  /** 场景内执行器引用或执行器自己的调用引用。 */
  executorRef: string;
  /** 单次执行允许的毫秒预算。 */
  timeoutMs: number;
}
/** 独立于样例的服务端执行计划；发布后 planId 不可原地覆盖。 */
export interface Plan {
  /** 场景归属应用，参与业务数据隔离与定位。 */
  appId: string;
  /** 应用内唯一场景标识。 */
  sceneId: string;
  /** 发布后不可原地覆盖的规则计划标识。 */
  planId: string;
  /** 双边比对、单边校验或仅观测。 */
  validationType: ValidationType;
  /** 等待数据侧到齐的毫秒时限。 */
  evidenceTimeoutMs: number;
  /** 每个数据侧允许的生产者身份，由采集点生成。 */
  sources: Record<string, string>;
  /** 执行器引用到部署执行参数的映射。 */
  executors: Record<string, Executor>;
  /** 检查项定义或当前试算的逐项执行结果。 */
  checks: Rule[];
}
/** 单侧采集点：从原始 args/result/context 提取结果、依据和关联键。 */
export interface Point {
  /** 采集生产者或执行者认证身份。 */
  principal: string;
  /** 采集方法完整签名，空时由注解或显式SDK绑定。 */
  method: string;
  /** RETURN或AFTER_COMMIT，后者要求真实事务提交。 */
  timing: string;
  /** 该采集点的args/result/context脱敏输入样例。 */
  sample: Json;
  /** SDK侧路径提取和关联定义。 */
  binding: {
    /** 采集点唯一标识，供注解和SDK配置引用。 */
    bindingId: string;
    /** 当前数据侧角色，同一场景内保持唯一。 */
    side: string;
    /** 从原始样例根提取实际结果的JSON Pointer。 */
    resultPath: string;
    /** 从原始样例根提取判定依据的JSON Pointer。 */
    contextPath: string;
    /** 统一关联字段名到本侧取值路径的映射。 */
    keyPaths: Record<string, string>;
    /** 业务稳定观测时间的JSON Pointer；空时使用SDK默认采集时间。 */
    observedAtPath?: string;
    /** 关联值标准化参数，服务端按SDK协议检查。 */
    keyTransforms: Record<string, unknown>;
    [key: string]: unknown;
  };
}
export interface Fixture {
  /** 样例、算子或参数的可读标识。 */
  name: string;
  /** side到该侧原始样例的映射。 */
  samples: Record<string, Json>;
  /** 检查期望值或附加样例按checkId声明的预期状态。 */
  expected: Record<string, string>;
}
/** 可保存和导入导出的完整设计；投递设置与 SDK 协议一致。 */
/** 单通道上下文传播配置，与 SDK PropagationOptions.Channel 对齐。 */
export interface PropagationChannel {
  /** 关闭、显式附件或者中间件适配器。 */
  mode: "DISABLED" | "EXPLICIT" | "MIDDLEWARE";
  /** 注册的中间件适配器标识，显式附件模式不使用。 */
  adapterId?: string;
  /** 是否允许发送端注入。 */
  inject: boolean;
  /** 是否允许接收端恢复。 */
  extract: boolean;
  /** 允许透传的场景标识白名单。 */
  scenes: string[];
  /** 初始化能力检查失败时的行为。 */
  unsupportedPolicy: "DISABLE_AND_COUNT" | "FAIL_STARTUP";
}
/** 完整场景设计及投递、关联配置。 */
export interface Design {
  /** 逻辑通道名到配置的映射，不配置即全部关闭。 */
  propagation: { channels: Record<string, PropagationChannel> };
  /** 服务端规则计划，不携带原始试算样例。 */
  plan: Plan;
  /** 各数据侧的采集定义与脱敏样例。 */
  points: Point[];
  /** 业务执行批次，同一对账实例各侧保持一致。 */
  runId: string;
  /** 数据语义阶段，例如CALCULATION与COMMIT。 */
  stage: string;
  /** 零到一的确定性采样比例，零表示停止采样。 */
  sampleRate: number;
  /** RULE各侧取业务键，CONTEXT传播共享关联上下文。 */
  correlationMode: "RULE" | "CONTEXT";
  /** 配置式上下文入口签名，需要覆盖各侧采集调用。 */
  scopeMethod: string;
  /** 调用方确认已使用注解或SDK建立并传播上下文。 */
  sharedContextProvided: boolean;
  /** 附加测试向量，可声明正常及异常预期。 */
  fixtures: Fixture[];
  /** ASYNC异步隔离或SYNC同步发送。 */
  deliveryMode: "ASYNC" | "SYNC";
  /** DROP_AND_COUNT丢弃计数或CALLER_RUNS调用线程执行。 */
  overflowPolicy: "DROP_AND_COUNT" | "CALLER_RUNS";
  /** 每个SDK投递线程池的工作线程数。 */
  workerThreads: number;
  /** SDK异步等待队列上限。 */
  queueCapacity: number;
  /** 一次上报允许的发送尝试总次数。 */
  sendAttempts: number;
  /** 投递等待总预算，单位毫秒。 */
  sendTimeoutMs: number;
  /** 序列化采集快照允许的最大字节数。 */
  maxSnapshotBytes: number;
  /** 采集快照允许的最大JSON嵌套深度。 */
  maxSnapshotDepth: number;
  /** SDK关闭时等待队列排空的毫秒预算。 */
  shutdownTimeoutMs: number;
}
export interface SceneKey {
  /** 场景归属应用，参与业务数据隔离与定位。 */
  appId: string;
  /** 应用内唯一场景标识。 */
  sceneId: string;
}
/** 列表只接收轻量摘要，不包含完整采集样例。 */
export interface Scene extends SceneKey {
  /** 服务端摘要键，仅用于列表选择，不作为业务请求字段上送。 */
  sceneKey: string;
  /** 服务端并发控制序号，修改后递增。 */
  revision: number;
  /** 场景生命周期或检查项的执行状态。 */
  status: SceneStatus;
  /** 场景可读名称。 */
  title: string;
  /** 场景负责人展示信息，不授予权限。 */
  owner: string;
  /** 用途或算子参数说明。 */
  description: string;
  /** 已发布不可变快照键，空值表示尚未发布。 */
  publishedKey?: string;
  /** 当前已发布规则计划标识。 */
  publishedPlanId?: string;
  /** 最后修改时间，Unix毫秒。 */
  updatedAt: number;
}
export interface Detail {
  /** 当前场景摘要，包含平台状态与并发序号。 */
  scene: Scene;
  /** 可编辑完整设计草稿。 */
  design: Design;
  /** 当前草稿是否不同于已发布内容。 */
  unpublishedChanges: boolean;
}
export interface ScenePage {
  /** 当前有界分页中的场景摘要。 */
  items: Scene[];
  /** 下一页游标，没有下一页时为空。 */
  next: string | null;
}
export interface Change extends SceneKey {
  /** 提交时预期的并发序号，新建使用零。 */
  expectedRevision: number;
  /** 用户填写的操作说明。 */
  note?: string;
}
export interface Save extends Change {
  /** 可编辑完整设计草稿。 */
  design: Design;
  /** 场景可读名称。 */
  title: string;
  /** 场景负责人展示信息，不授予权限。 */
  owner: string;
  /** 用途或算子参数说明。 */
  description: string;
}
/** 目录由后端返回；前端只解释展示元数据，不执行规则。 */
export interface Operator {
  /** 后端提供的中文名称；可选以兼容旧目录，不能作为执行编码。 */
  displayName?: string;
  /** 后端标识实现来源；保留开放字符串以兼容后续配置型算子。 */
  origin?: string;
  /** 样例、算子或参数的可读标识。 */
  name: string;
  /** 算子分类：转换、比较、表达式或聚合。 */
  category: string;
  /** 用途或算子参数说明。 */
  description: string;
  /** 服务端提供的算子专属参数元数据。 */
  parameters: {
    /** 后端定义的参数中文名称；未知扩展无需前端增加映射。 */
    displayName?: string;
    /** 样例、算子或参数的可读标识。 */
    name: string;
    /** 执行方式或参数值类型。 */
    type: string;
    /** 是否为必须满足的检查或必填参数。 */
    required: boolean;
    /** 用途或算子参数说明。 */
    description: string;
  }[];
  [key: string]: unknown;
}
export interface Catalog {
  /** 当前服务端已注册且可配置的算子目录。 */
  operators: Operator[];
  /** 服务端支持的输入验证形态。 */
  validationTypes: ValidationType[];
  /** 服务端支持的规则语义类型。 */
  ruleModes: RuleMode[];
  /** 协议定义的执行器类型列表。 */
  executorTypes: ExecutorType[];
  /** 当前部署真正可用的执行器类型。 */
  availableExecutorTypes: ExecutorType[];
  /** 当前平台已注册的可信Java扩展名称。 */
  extensions: string[];
  /** 当前配置的远程调用引用，不包含调用凭据。 */
  remoteRefs: string[];
}
export interface CheckResult {
  /** 计划内唯一检查标识，与报告和样例预期对应。 */
  checkId: string;
  /** 场景生命周期或检查项的执行状态。 */
  status: string;
  /** 引擎认定的实际值，用于解释检查结论。 */
  actual: unknown;
  /** 检查期望值或附加样例按checkId声明的预期状态。 */
  expected: unknown;
  /** 执行结论原因，可用于问题分析。 */
  reason?: string;
  /** 服务端返回的操作或接入提示。 */
  message?: string;
  [key: string]: unknown;
}
export interface Trial {
  /** 样例、算子或参数的可读标识。 */
  name: string;
  /** 每侧提取出的关联键，便于诊断不匹配。 */
  matchKeys: Record<string, string>;
  /** 平台提取出的各侧事件快照。 */
  results: unknown;
  /** 检查项定义或当前试算的逐项执行结果。 */
  checks: CheckResult[];
  /** 按checkId索引的中间表达式执行轨迹。 */
  traces: Record<string, unknown>;
}
/** valid 只说明配置可执行，业务检查 PASS/FAIL 需逐项阅读。 */
export interface Preview {
  /** 配置是否可执行，不等于全部业务规则通过。 */
  valid: boolean;
  /** 冻结或试算生成的SDK采集配置。 */
  reconcile: unknown;
  /** 服务端规则计划，不携带原始试算样例。 */
  plan: Plan;
  /** 服务端生成的规则及采集配置内容摘要。 */
  digest: string;
  /** 阻止试算通过或发布的错误。 */
  errors: string[];
  /** 接入提示，不等于业务检查成功。 */
  warnings: string[];
  /** 默认样例和附加样例的真实试算报告。 */
  trials: Trial[];
}
export interface HistoryRow {
  /** 服务端并发控制序号，修改后递增。 */
  revision: number;
  /** SAVE、COPY、PUBLISH、PAUSE等历史操作类型。 */
  operation: string;
  /** 场景生命周期或检查项的执行状态。 */
  status: string;
  /** 服务端认证得到的实际操作者。 */
  actor: string;
  /** 用户填写的操作说明。 */
  note: string;
  /** 历史记录创建时间，Unix毫秒。 */
  createdAt: number;
  [key: string]: unknown;
}
export interface Artifact {
  /** 冻结或试算生成的SDK采集配置。 */
  reconcile: unknown;
  /** 导出配置涉及的场景和平台状态。 */
  scenes: Scene[];
  /** 服务端返回的操作或接入提示。 */
  message: string;
}
