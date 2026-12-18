import type { Catalog, Design, Json, Operator, Point } from '../../types';
import { deliveryDefaults } from '../../domain/design';
import { clone, getAt, parseJson } from '../../shared/json';

/** 目前向导实际支持的采集入口；消息订阅、CDC 不伪装成已实现的选项。 */
export type CaptureSource = 'SDK' | 'SPRING_AOP';
/** 单边的采集位置和原始样例，样例在编辑过程中保留原始文本。 */
export interface SourceInput {
  /** 已在平台授权的生产者身份。 */ principal: string;
  /** args/result/context 脱敏 JSON 文本；非法文本也保留供修正。 */ sample: string;
  /** 普通 Spring 或 Boot 的完整方法签名；显式 SDK 不填写。 */ method: string;
}
/** 两边映射到同名业务键；不按到达顺序或 traceId 猜测配对关系。 */
export interface KeyMapping {
  /** 统一字段名，例如 operation 或 item。 */ alias: string;
  /** 基准侧原始样例取值路径。 */ baseline: string;
  /** 候选侧原始样例取值路径。 */ candidate: string;
  /** 双方共同的键标准化方式。 */ transform: 'STRING' | 'DECIMAL';
}
/** 简单比较规则；复杂表达式、条件、集合和脚本继续交给完整编辑器。 */
export interface ComparisonInput {
  /** 相对基准侧 result 的 JSON Pointer。 */ baseline: string;
  /** 相对候选侧 result 的 JSON Pointer。 */ candidate: string;
  /** 单边模式的预期常量，使用 JSON 文本保留类型。 */ expected: string;
  /** 从后端 COMPARISON 目录选出的算子编码。 */ operator: string;
  /** 本组样例应通过还是应被识别为差异；由后端真实引擎验证。 */ expectedStatus: 'PASS' | 'FAIL';
}
/** 四步向导状态；凭据不进入草稿或导出物。 */
export interface QuickSetup {
  /** 用户可读名称。 */ title: string;
  /** 计划归属应用，不自动等于生产者身份。 */ appId: string;
  /** 应用内唯一场景。 */ sceneId: string;
  /** 本次草稿自动生成的不可变计划标识；生成后固定。 */ planId: string;
  /** 显式采集或 Spring 方法代理。 */ source: CaptureSource;
  /** 双边比较或单边结果与预期值比较。 */ validationType: 'PAIR_COMPARE' | 'SINGLE_VALIDATE';
  /** 计算时刻或业务已成功提交的事实。 */ stage: 'CALCULATION' | 'COMMITTED';
  /** 各侧来源配置，单边模式只使用候选侧。 */ sources: Record<'BASELINE' | 'CANDIDATE', SourceInput>;
  /** 组成业务关联键的字段列表。 */ keys: KeyMapping[];
  /** 一次请求允许配置多条必须满足的检查。 */ comparisons: ComparisonInput[];
  /** 从平台首次接收证据起的等待秒数。 */ waitSeconds: number;
  /** 双方共同的确定性采样比例；提交事实默认使用全量。 */ sampleRate: number;
  /** 防止把提交事实错当成方法返回值的显式确认。 */ committedAcknowledged: boolean;
}

/** 创建限额限次示例字段；身份和场景要求用户自己填写，防止误发到演示应用。 */
export function createQuickSetup(): QuickSetup {
  const sample = (candidate: boolean) => JSON.stringify({
    args: [{ requestId: 'request-1001', ruleCode: 'daily' }],
    result: candidate ? { pass: true } : { allowed: true },
    context: { usedCount: 2, requestedCount: 1, limitCount: 3 },
  }, null, 2);
  return {
    // 普通 HTTP 部署可能没有 randomUUID；标识仅用于区分草稿，不作为安全凭据。
    title: '', appId: '', sceneId: '', planId: 'quick-' +
      (globalThis.crypto?.randomUUID?.() || Date.now().toString(36) + '-' + Math.random().toString(36).slice(2)),
    source: 'SDK', validationType: 'PAIR_COMPARE', stage: 'CALCULATION',
    sources: {
      BASELINE: { principal: '', method: '', sample: sample(false) },
      CANDIDATE: { principal: '', method: '', sample: sample(true) },
    },
    keys: [
      { alias: 'operation', baseline: '/args/0/requestId', candidate: '/args/0/requestId', transform: 'STRING' },
      { alias: 'item', baseline: '/args/0/ruleCode', candidate: '/args/0/ruleCode', transform: 'STRING' },
    ],
    comparisons: [{ baseline: '/allowed', candidate: '/pass', expected: 'true', operator: 'EQUAL', expectedStatus: 'PASS' }],
    waitSeconds: 30, sampleRate: 1, committedAcknowledged: false,
  };
}

/** 向导只显示不需要专属必填参数的比较算子，其余算子在完整编辑器配置。 */
export function quickOperators(catalog: Catalog | null): Operator[] {
  return (catalog?.operators || []).filter(o => o.category === 'COMPARISON' &&
    !(o.parameters || []).some(p => p.required));
}

/** 检查协议标识，错误提示使用业务名称，不自动清洗为另一个身份。 */
function identifier(value: string, label: string) {
  if (!/^[A-Za-z0-9_.:-]{1,128}$/.test(value)) throw Error(label + '需为 1～128 位字母、数字、下划线、点、冒号或短横线');
}

/** 解析样例并要求完整采集根；只在生成时严格校验，编辑时不丢弃非法文本。 */
export function sourceSample(input: SourceInput): Record<string, Json> {
  if (new TextEncoder().encode(input.sample).length > 262144) throw Error('单侧样例不能超过 256 KiB');
  const value = parseJson(input.sample);
  if (!value || typeof value !== 'object' || Array.isArray(value) ||
      !Array.isArray((value as Record<string, unknown>).args) ||
      !Object.hasOwn(value, 'result') || !Object.hasOwn(value, 'context'))
    throw Error('样例必须包含 args 数组、result 和 context');
  return value as Record<string, Json>;
}

/** 路径检查只确认样例中存在字段；值语义、关联键一致性和规则结论交给后端。 */
function requirePath(sample: unknown, path: string, label: string) {
  if ((path !== '' && !path.startsWith('/')) || /~(?![01])/.test(path) || getAt(sample, path) === undefined)
    throw Error(label + '的路径不存在或不合法：' + path);
}

/** 按当前步骤校验；下一步只依赖已填写信息，生成时再检查全部步骤。 */
export function validateQuickStep(input: QuickSetup, step: number, catalog: Catalog | null): void {
  const sides = input.validationType === 'PAIR_COMPARE' ? ['BASELINE', 'CANDIDATE'] as const : ['CANDIDATE'] as const;
  if (step === 0) {
    identifier(input.appId, '归属应用'); identifier(input.sceneId, '场景标识'); identifier(input.planId, '计划标识');
    if (!input.title.trim() || input.title.length > 128) throw Error('请填写不超过 128 字的场景名称');
    if (!['SDK', 'SPRING_AOP'].includes(input.source)) throw Error('该采集入口尚未实现');
    if (!['PAIR_COMPARE', 'SINGLE_VALIDATE'].includes(input.validationType)) throw Error('请选择双边或单边验证');
    if (!['CALCULATION', 'COMMITTED'].includes(input.stage)) throw Error('请选择明确的数据阶段');
    for (const side of sides) {
      identifier(input.sources[side].principal, side + ' 生产者');
      sourceSample(input.sources[side]);
      if (input.source === 'SPRING_AOP' && !input.sources[side].method.trim()) throw Error('Spring AOP 需要填写完整方法签名');
    }
  }
  if (step === 1) {
    if (!input.keys.length || input.keys.length > 16) throw Error('关联字段数量须为 1～16');
    const names = new Set<string>();
    for (const key of input.keys) {
      identifier(key.alias, '关联字段别名');
      if (names.has(key.alias)) throw Error('关联字段别名不能重复');
      names.add(key.alias);
      if (!['STRING', 'DECIMAL'].includes(key.transform)) throw Error('请选择关联字段转换方式');
      for (const side of sides) {
        const sample = sourceSample(input.sources[side]);
        const path = side === 'BASELINE' ? key.baseline : key.candidate;
        requirePath(sample, path, side + ' 关联字段');
        const value = getAt(sample, path);
        if (value === null || value === '' || typeof value === 'object') throw Error('关联字段必须是非空标量');
      }
    }
  }
  if (step === 2) {
    if (!catalog) throw Error('请先连接平台，读取后端算子目录');
    if (!catalog.validationTypes.includes(input.validationType) || !catalog.availableExecutorTypes.includes('BUILTIN') || !catalog.ruleModes.includes('FIELD_COMPARE'))
      throw Error('当前平台没有启用所需的内置比较能力');
    if (!input.comparisons.length || input.comparisons.length > 20) throw Error('向导支持 1～20 条检查，复杂规则可进入完整编辑器');
    const available = new Set(quickOperators(catalog).map(o => o.name));
    for (const rule of input.comparisons) {
      if (!available.has(rule.operator)) throw Error('请从当前后端目录选择可用算子');
      if (!['PASS', 'FAIL'].includes(rule.expectedStatus)) throw Error('请填写样例预期结论');
      requirePath(sourceSample(input.sources.CANDIDATE).result, rule.candidate, '候选结果');
      if (input.validationType === 'PAIR_COMPARE') requirePath(sourceSample(input.sources.BASELINE).result, rule.baseline, '基准结果');
      else parseJson(rule.expected);
    }
  }
  if (step === 3) {
    if (!Number.isFinite(input.waitSeconds) || input.waitSeconds < .001 || input.waitSeconds > 604800) throw Error('等待时间须为 0.001 秒～7 天');
    if (!Number.isFinite(input.sampleRate) || input.sampleRate <= 0 || input.sampleRate > 1) throw Error('采样比例须大于 0 且不超过 1');
    if (input.stage === 'COMMITTED' && (!input.committedAcknowledged || input.sampleRate !== 1))
      throw Error('提交事实使用全量采集，并需确认在事务成功提交后采集');
  }
}

/** 只构造已有 Design 协议；后端负责校验、生成 SDK 配置、试算和持久化。 */
export function buildQuickDesign(input: QuickSetup, catalog: Catalog | null): Design {
  for (let step = 0; step < 4; step++) validateQuickStep(input, step, catalog);
  const sides = input.validationType === 'PAIR_COMPARE' ? ['BASELINE', 'CANDIDATE'] as const : ['CANDIDATE'] as const;
  const points: Point[] = sides.map(side => ({
    principal: input.sources[side].principal,
    method: input.source === 'SPRING_AOP' ? input.sources[side].method.trim() : '',
    timing: input.stage === 'COMMITTED' ? 'AFTER_COMMIT' : 'RETURN',
    sample: sourceSample(input.sources[side]),
    binding: {
      bindingId: input.planId + '-' + side.toLowerCase(), side,
      resultPath: '/result', contextPath: '/context',
      keyPaths: Object.fromEntries(input.keys.map(k => [k.alias, side === 'BASELINE' ? k.baseline : k.candidate])),
      keyTransforms: Object.fromEntries(input.keys.map(k => [k.alias, k.transform])),
    },
  }));
  const checks = input.comparisons.map((rule, index) => ({
    checkId: 'CHECK_' + (index + 1), mode: 'FIELD_COMPARE' as const,
    executorRef: 'platform', validatorId: 'BUILTIN', required: true,
    params: {
      left: { path: '/results/CANDIDATE/result' + rule.candidate },
      right: input.validationType === 'PAIR_COMPARE'
        ? { path: '/results/BASELINE/result' + rule.baseline }
        : { literal: parseJson(rule.expected) as Json },
      operator: rule.operator,
    },
  }));
  return clone({
    ...deliveryDefaults, propagation: { channels: {} },
    plan: {
      appId: input.appId, sceneId: input.sceneId, planId: input.planId,
      validationType: input.validationType, evidenceTimeoutMs: Math.round(input.waitSeconds * 1000),
      sources: {}, executors: { platform: { executorRef: 'platform', type: 'BUILTIN', principal: 'platform', timeoutMs: 5000 } }, checks,
    },
    points, runId: 'default', stage: input.stage, sampleRate: input.sampleRate,
    correlationMode: 'RULE', scopeMethod: '', sharedContextProvided: false,
    fixtures: [{ name: '接入向导预期验证',
      samples: Object.fromEntries(points.map(p => [p.binding.side, p.sample])),
      expected: Object.fromEntries(checks.map((check, i) => [check.checkId, input.comparisons[i].expectedStatus])),
    }],
  } as Design);
}
