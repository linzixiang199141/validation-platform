import { state } from "../../core/state.js";

/** 规则和表达式初始结构，业务判定仍由使用者明确选择。 */
/** 固定节点工厂；生成的结构由真实引擎解释。 */
function path(value) {
  return { path: value };
}

function expr(op, a, b) {
  return { op, args: [a, b] };
}

/** 模式切换生成对应参数结构，不把旧模式参数静默带入新模式。 */
function defaultParams(mode) {
  const constructors = {
    FIELD_COMPARE: () => ({
      left: path("/results/CANDIDATE/result/allowed"),
      right: { literal: true },
      operator: "EQUAL",
    }),
    ASSERTION: () => ({ assertion: { literal: true } }),
    AGGREGATE_COMPARE: () => ({
      left: {
        aggregate: "COUNT",
        source: path("/results/BASELINE/result/items"),
      },
      right: {
        aggregate: "COUNT",
        source: path("/results/CANDIDATE/result/items"),
      },
      operator: "EQUAL",
    }),
    COMPLETENESS: () => ({
      sides: state.design.points.map((p) => p.binding.side),
    }),
  };
  return constructors[mode]();
}

/** 节点类型默认形态；允许嵌套表达式、集合、投影与聚合。 */
function newNode(kind) {
  const nodes = {
    path: () => path("/results/CANDIDATE/result/allowed"),
    literal: () => ({ literal: 0 }),
    op: () => expr("ADD", { literal: 0 }, { literal: 0 }),
    aggregate: () => ({
      aggregate: "COUNT",
      source: path("/results/CANDIDATE/result/items"),
    }),
    object: () => ({ object: { key: path("/id") } }),
    select: () => ({
      select: { source: path("/results/CANDIDATE/result/items"), steps: [] },
    }),
  };
  return nodes[kind]();
}

export { path, expr, defaultParams, newNode };
