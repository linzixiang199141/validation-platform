import { deliveryDefaults } from "../../core/defaults.js";
import { copy } from "../../shared/json.js";
import { expr, path } from "../rules/factories.js";

/** 限额限次与嵌套集合的可编辑模板，仅提供样例，不推断业务规则。 */
/** 基础限额限次设计：依据放在 args[0]，兼容现有 Spring AOP。 */
function demo() {
  const basis = {
    requestId: "LIMIT-1001",
    usedTimes: 4,
    requestedTimes: 1,
    limitTimes: 5,
    usedAmount: "800.00",
    requestedAmount: "200.00",
    limitAmount: "1000.00",
  };
  return {
    plan: {
      appId: "trade-source",
      sceneId: "LIMIT_CHECK",
      planId: "limit-quality",
      validationType: "PAIR_COMPARE",
      sources: {},
      evidenceTimeoutMs: 30000,
      executors: {
        platform: {
          executorRef: "platform",
          principal: "platform",
          type: "BUILTIN",
          timeoutMs: 5000,
        },
      },
      checks: [
        pairRule(),
        limitRule("times"),
        limitRule("amount"),
        finalRule(),
      ],
    },
    runId: "default",
    stage: "CALCULATION",
    sampleRate: 0.1,
    correlationMode: "RULE",
    scopeMethod: "",
    sharedContextProvided: false,
    ...deliveryDefaults,
    points: ["BASELINE", "CANDIDATE"].map((side, i) => ({
      principal: "trade-source",
      method: "",
      timing: "RETURN",
      binding: {
        bindingId: i ? "limit-new" : "limit-old",
        side,
        resultPath: "/result",
        contextPath: "/args/0",
        keyPaths: { requestId: "/args/0/requestId" },
        keyTransforms: {},
      },
      sample: {
        args: [copy(basis)],
        result: i
          ? { allowed: true, timesAllowed: true, amountAllowed: true }
          : { allowed: true },
        context: {},
      },
    })),
    fixtures: [],
  };
}

function pairRule() {
  return {
    checkId: "OLD_NEW_EQUAL",
    mode: "FIELD_COMPARE",
    executorRef: "platform",
    validatorId: "BUILTIN",
    required: true,
    params: {
      left: path("/results/CANDIDATE/result/allowed"),
      right: path("/results/BASELINE/result/allowed"),
      operator: "EQUAL",
    },
  };
}

/** 模板只生成可编辑规则，不从样例数值推断业务判定口径。 */
function limitRule(kind) {
  const amount = kind === "amount",
    base = "/results/CANDIDATE/evidence/",
    names = amount
      ? ["usedAmount", "requestedAmount", "limitAmount"]
      : ["usedTimes", "requestedTimes", "limitTimes"];
  const p = names.map((n) =>
    amount ? { path: base + n, transform: "DECIMAL" } : path(base + n),
  );
  return {
    checkId: amount ? "AMOUNT_CORRECT" : "TIMES_CORRECT",
    mode: "FIELD_COMPARE",
    executorRef: "platform",
    validatorId: "BUILTIN",
    required: true,
    params: {
      left: path(
        "/results/CANDIDATE/result/" +
          (amount ? "amountAllowed" : "timesAllowed"),
      ),
      right: expr("LTE", expr("ADD", p[0], p[1]), p[2]),
      operator: "EQUAL",
    },
  };
}

/** 最终放行必须由已验证的两个分项组合，避免只验证分项而遗漏最终决策。 */
function finalRule() {
  return {
    checkId: "FINAL_DECISION",
    mode: "FIELD_COMPARE",
    executorRef: "platform",
    validatorId: "BUILTIN",
    required: true,
    params: {
      left: path("/results/CANDIDATE/result/allowed"),
      right: expr(
        "AND",
        path("/results/CANDIDATE/result/timesAllowed"),
        path("/results/CANDIDATE/result/amountAllowed"),
      ),
      operator: "EQUAL",
    },
  };
}

/** 真实嵌套集合示例，双方字段不同且顺序不同。 */
function collectionDemo() {
  const d = demo();
  d.plan.planId = "limit-items";
  d.points[0].sample.result = {
    groups: [
      {
        limits: [
          { id: "A", used: 2, active: true },
          { id: "X", used: 9, active: false },
        ],
      },
      { limits: [{ id: "B", used: 3, active: true }] },
    ],
  };
  d.points[1].sample.result = {
    data: {
      items: [
        { limitCode: "B", usage: { count: 3 }, enabled: true },
        { limitCode: "A", usage: { count: 2 }, enabled: true },
      ],
    },
  };
  const select = (side, source, steps) => ({
    aggregate: "KEYED_SET",
    source: {
      select: { source: path("/results/" + side + "/result/" + source), steps },
    },
    keyPath: "/key",
    valuePath: "/count",
  });
  d.plan.checks = [
    {
      checkId: "LIMIT_ITEMS_EQUAL",
      mode: "FIELD_COMPARE",
      executorRef: "platform",
      validatorId: "BUILTIN",
      required: true,
      params: {
        left: select("CANDIDATE", "data/items", [
          { operation: "FILTER", predicate: path("/enabled") },
          {
            operation: "PROJECT",
            value: {
              object: { key: path("/limitCode"), count: path("/usage/count") },
            },
          },
        ]),
        right: select("BASELINE", "groups", [
          { operation: "FLATTEN", value: path("/limits") },
          { operation: "FILTER", predicate: path("/active") },
          {
            operation: "PROJECT",
            value: { object: { key: path("/id"), count: path("/used") } },
          },
        ]),
        operator: "EQUAL",
      },
    },
  ];
  return d;
}

export { demo, pairRule, limitRule, finalRule, collectionDemo };
