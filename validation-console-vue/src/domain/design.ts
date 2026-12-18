import type { Design, Expression, RuleMode, RuleParams } from "../types";
import limit from "../templates/limit.json";
import collection from "../templates/collection.json";
import { clone } from "../shared/json";
/** 旧草稿缺少投递参数时补齐，与 SDK 当前默认值一致。 */
export const deliveryDefaults = {
  deliveryMode: "ASYNC" as const,
  overflowPolicy: "DROP_AND_COUNT" as const,
  workerThreads: 2,
  queueCapacity: 1024,
  sendAttempts: 3,
  sendTimeoutMs: 3000,
  maxSnapshotBytes: 1048576,
  maxSnapshotDepth: 32,
  shutdownTimeoutMs: 10000,
};
/** 从可独立维护的业务样例构造设计；不依赖原生控制台模块。 */
export function sampleDesign(kind: "limit" | "collection" = "limit"): Design {
  return normalizeDesign(clone(kind === "limit" ? limit : collection));
}
/** 导入只补默认值，不删除扩展参数；深层业务合法性仍由平台验证。 */
export function normalizeDesign(input: unknown): Design {
  if (!input || typeof input !== "object") throw Error("草稿必须是 JSON 对象");
  const d = input as Design;
  if (
    !d.plan ||
    !Array.isArray(d.points) ||
    !d.points.length ||
    !Array.isArray(d.plan.checks) ||
    !d.plan.executors ||
    !Array.isArray(d.fixtures)
  )
    throw Error("不是有效设计草稿，请导入 validation-design.json");
  if (
    d.points.some(
      (p) => !p.binding || !p.sample || typeof p.sample !== "object",
    )
  )
    throw Error("采集点缺少 binding 或对象样例");
  return Object.assign(
    {},
    deliveryDefaults,
    {
      scopeMethod: "",
      sharedContextProvided: false,
      propagation: { channels: {} },
    },
    clone(d),
  );
}
/** 规则模式切换时创建明确初值，切换前由界面确认替换。 */
export function defaultParams(mode: RuleMode, sides: string[]): RuleParams {
  const factories: Record<RuleMode, () => RuleParams> = {
    FIELD_COMPARE: () => ({
      left: { path: "/results/CANDIDATE/result/allowed" },
      right: { literal: true },
      operator: "EQUAL",
    }),
    ASSERTION: () => ({ assertion: { literal: true } }),
    AGGREGATE_COMPARE: () => ({
      left: {
        aggregate: "COUNT",
        source: { path: "/results/BASELINE/result/items" },
      },
      right: {
        aggregate: "COUNT",
        source: { path: "/results/CANDIDATE/result/items" },
      },
      operator: "EQUAL",
    }),
    COMPLETENESS: () => ({ sides: [...sides] }),
  };
  return factories[mode]();
}
/** 表达式编辑器可组合的六种基本节点；算子名称实际从后端获取。 */
export function newNode(kind: string): Expression {
  const factories: Record<string, () => Expression> = {
    path: () => ({ path: "" }),
    literal: () => ({ literal: 0 }),
    op: () => ({ op: "ADD", args: [{ literal: 0 }, { literal: 0 }] }),
    aggregate: () => ({ aggregate: "COUNT", source: { path: "" } }),
    object: () => ({ object: { key: { path: "/id" } } }),
    select: () => ({ select: { source: { path: "" }, steps: [] } }),
  };
  return (factories[kind] || factories.path)();
}
