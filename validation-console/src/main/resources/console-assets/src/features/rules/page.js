import { dirty, state } from "../../core/state.js";
import { button, el, panel } from "../../shared/dom.js";
import { finalRule, limitRule, pairRule } from "../templates/limit.js";
import { defaultParams } from "./factories.js";
import { choose, field, jsonInput, textInput } from "../../shared/forms.js";
import { labels } from "../../core/labels.js";
import { opNames, paramsEditor, operatorLabel } from "./catalog.js";
import { describe, nodeEditor, ruleRoot } from "./expression.js";
import { render } from "../../core/render-channel.js";
import { fieldTree } from "../../shared/field-tree.js";

/** 检查项编排，协调规则模式、执行方式和表达式编辑。 */
/** 检查项编辑；RuleMode 和 ExecutorType 始终分别展示。 */
function rulesPage(main) {
  const d = state.design;
  if (d.plan.validationType === "OBSERVE_ONLY") {
    main.append(
      panel(
        "仅观测无需配置规则",
        el("p", {}, "采集数据后只记录观测结果，无法认定质量通过。"),
      ),
    );
    return;
  }
  if (!state.catalog) {
    main.append(
      panel(
        "先连接平台",
        el("p", {}, "输入管理员令牌并连接，以实际部署的算子目录编排规则。"),
      ),
    );
    return;
  }
  main.append(
    panel(
      "规则模板",
      el(
        "div",
        { class: "actions" },
        button("＋ 新老字段一致", () => addRule(pairRule())),
        button("＋ 限次判定", () => addRule(limitRule("times"))),
        button("＋ 限额判定", () => addRule(limitRule("amount"))),
        button("＋ 最终放行组合", () => addRule(finalRule())),
        button("＋ 自定义规则", () =>
          addRule({
            checkId: "CUSTOM",
            mode: "FIELD_COMPARE",
            executorRef: "platform",
            validatorId: "BUILTIN",
            required: true,
            params: defaultParams("FIELD_COMPARE"),
          }),
        ),
      ),
      el(
        "p",
        { class: "hint" },
        "限额限次模板默认：已用不包含本次，达到上限允许。请确认业务口径并映射实际字段。金额使用字符串 + DECIMAL。",
      ),
    ),
  );
  d.plan.checks.forEach((rule, i) => {
    const exec = d.plan.executors[rule.executorRef] || { type: "BUILTIN" };
    const card = panel("检查项 " + (i + 1));
    card.classList.add("rule-card");
    card.append(
      el(
        "div",
        { class: "grid three" },
        field(
          "规则标识",
          textInput(rule.checkId, (v) => (rule.checkId = v)),
        ),
        field(
          "RuleMode",
          choose(
            rule.mode,
            ["FIELD_COMPARE", "ASSERTION", "AGGREGATE_COMPARE", "COMPLETENESS"],
            (v) => {
              rule.mode = v;
              if (exec.type === "BUILTIN") rule.params = defaultParams(v);
            },
          ),
        ),
        field(
          "执行器引用 / ExecutorType",
          choose(
            rule.executorRef,
            Object.entries(d.plan.executors).map(([key, e]) => ({
              value: key,
              label: key + " · " + labels[e.type],
            })),
            (v) => {
              rule.executorRef = v;
              const e = d.plan.executors[v];
              rule.params =
                e.type === "SCRIPT"
                  ? {
                      script:
                        "return input.results.CANDIDATE.result.allowed == true",
                    }
                  : defaultParams(rule.mode);
              rule.validatorId = "BUILTIN";
            },
          ),
        ),
      ),
      el(
        "label",
        { class: "checkline" },
        el("input", {
          type: "checkbox",
          checked: rule.required,
          onchange: (e) => {
            dirty();
            rule.required = e.target.checked;
          },
        }),
        "必须通过（参与最终通过认定）",
      ),
    );
    if (exec.type === "BUILTIN") {
      const p = rule.params;
      if (["FIELD_COMPARE", "AGGREGATE_COMPARE"].includes(rule.mode)) {
        card.append(
          field(
            "比较算子",
            choose(
              p.operator || "EQUAL",
              opNames("COMPARISON"),
              (v) => (p.operator = v),
            ),
          ),
          paramsEditor("COMPARISON", p.operator, p, rule.checkId),
          el(
            "div",
            { class: "split" },
            nodeEditor(
              p.left,
              (v) => (p.left = v),
              "实际值 / 左值",
              0,
              rule.checkId + ".left",
            ),
            nodeEditor(
              p.right,
              (v) => (p.right = v),
              "期望值 / 右值",
              0,
              rule.checkId + ".right",
            ),
          ),
          el(
            "div",
            { class: "rule-description" },
            describe(p.left) +
              " " +
              operatorLabel("COMPARISON", p.operator) +
              " " +
              describe(p.right),
          ),
        );
      }
      if (rule.mode === "ASSERTION") {
        card.append(
          el(
            "label",
            { class: "checkline" },
            el("input", {
              type: "checkbox",
              checked: !!p.when,
              onchange: (e) => {
                dirty();
                if (e.target.checked) p.when = { literal: true };
                else delete p.when;
                render();
              },
            }),
            "仅在前置条件成立时检查（不满足为 SKIP）",
          ),
        );
        if (p.when)
          card.append(
            nodeEditor(
              p.when,
              (v) => (p.when = v),
              "适用条件",
              0,
              rule.checkId + ".when",
            ),
          );
        card.append(
          nodeEditor(
            p.assertion,
            (v) => (p.assertion = v),
            "必须为真的断言",
            0,
            rule.checkId + ".assertion",
          ),
          el(
            "div",
            { class: "rule-description" },
            describe(p.assertion) + " 必须为 true",
          ),
        );
      }
      if (rule.mode === "COMPLETENESS") {
        card.append(
          el(
            "p",
            {},
            "检查声明的数据侧。运行时缺侧超时由实例到期机制认定 MISSING。",
          ),
        );
        d.points.forEach((point) =>
          card.append(
            el(
              "label",
              { class: "checkline" },
              el("input", {
                type: "checkbox",
                checked: p.sides.includes(point.binding.side),
                onchange: (e) => {
                  dirty();
                  if (e.target.checked) p.sides.push(point.binding.side);
                  else
                    p.sides = p.sides.filter((s) => s !== point.binding.side);
                },
              }),
              point.binding.side,
            ),
          ),
        );
      }
    } else if (exec.type === "SCRIPT") {
      card.append(
        field(
          "平台 Lua 脚本",
          el("textarea", {
            rows: 8,
            value: rule.params.script || "",
            oninput: (e) => {
              dirty();
              rule.params.script = e.target.value;
            },
          }),
          "返回 boolean；input 为 ValidationTask，脚本不直接查询业务库。",
        ),
      );
    } else {
      card.append(
        field(
          "validatorId",
          exec.type === "EXTENSION"
            ? choose(
                rule.validatorId,
                state.catalog.extensions,
                (v) => (rule.validatorId = v),
              )
            : textInput(rule.validatorId, (v) => (rule.validatorId = v)),
        ),
        field(
          "扩展参数",
          jsonInput(
            rule.params,
            (v) => (rule.params = v),
            "扩展 " + rule.checkId,
          ),
        ),
        el(
          "p",
          { class: "hint" },
          exec.type === "EXTENSION"
            ? "试算调用当前平台已部署的可信扩展。"
            : "外部执行不在工作台试算，发布前需完成单独联调。",
        ),
      );
    }
    card.append(
      button(
        "删除检查项",
        () => {
          dirty();
          d.plan.checks.splice(i, 1);
          state.invalid.clear();
          render();
        },
        "danger",
      ),
    );
    main.append(card);
  });
  main.append(panel("上报后的字段树", fieldTree(ruleRoot())));
}

/** 为模板分配计划内唯一检查标识。 */
function addRule(rule) {
  const ids = new Set(state.design.plan.checks.map((x) => x.checkId));
  const base = rule.checkId;
  let i = 2;
  while (ids.has(rule.checkId)) rule.checkId = base + "_" + i++;
  dirty();
  state.design.plan.checks.push(rule);
  render();
}

export { rulesPage, addRule };
