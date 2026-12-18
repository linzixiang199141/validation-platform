import { dirty, state } from "../../core/state.js";
import { escapePointer, getAt } from "../../shared/json.js";
import { button, el } from "../../shared/dom.js";
import { choose, field, jsonInput } from "../../shared/forms.js";
import { newNode, path } from "./factories.js";
import { pathInput } from "../../shared/field-tree.js";
import { opNames, paramsEditor, operatorLabel } from "./catalog.js";
import { render } from "../../core/render-channel.js";

/** 递归表达式、嵌套字段、集合流水线编辑及可读表达式描述。 */
/** 从当前样例构建上报后的规则根，供字段选择和可读预览。 */
function ruleRoot() {
  const results = {};
  state.design.points.forEach((p) => {
    results[p.binding.side] = {
      result: getAt(p.sample, p.binding.resultPath),
      evidence: getAt(p.sample, p.binding.contextPath),
    };
  });
  return { results };
}

/** 可视化递归编辑表达式，生成原生规则 AST；CURRENT 指当前集合元素，ROOT 指完整任务。 */
function nodeEditor(node, set, title, depth = 0, key = title) {
  if (depth > 16)
    return el("div", { class: "callout error" }, "嵌套超过 16 层，请简化规则");
  const kind =
    ["path", "literal", "op", "aggregate", "object", "select"].find((k) =>
      Object.hasOwn(node, k),
    ) || "path";
  const box = el(
    "div",
    { class: "node" },
    el(
      "div",
      { class: "node-header" },
      el("strong", {}, title),
      choose(
        kind,
        [
          { value: "path", label: "字段取值" },
          { value: "literal", label: "固定值" },
          { value: "op", label: "计算表达式" },
          { value: "aggregate", label: "集合聚合" },
          { value: "object", label: "字段投影对象" },
          { value: "select", label: "集合处理流水线" },
        ],
        (v) => set(newNode(v)),
      ),
    ),
  );
  if (kind === "path") {
    box.append(
      field(
        "字段路径",
        pathInput(
          node.path,
          (v) => (node.path = v),
          ruleRoot(),
          node.scope !== "ROOT",
        ),
      ),
      field(
        "作用域",
        choose(
          node.scope || "CURRENT",
          [
            { value: "CURRENT", label: "CURRENT · 当前元素 / 顶层任务" },
            { value: "ROOT", label: "ROOT · 完整任务" },
          ],
          (v) => (node.scope = v),
        ),
      ),
    );
  }
  if (kind === "literal")
    box.append(
      field(
        "JSON 常量",
        jsonInput(node.literal, (v) => (node.literal = v), "常量 " + key),
      ),
    );
  if (kind === "op") {
    box.append(
      field(
        "表达式算子",
        choose(node.op, opNames("EXPRESSION"), (v) => (node.op = v)),
      ),
      paramsEditor("EXPRESSION", node.op, node, key),
    );
    (node.args || []).forEach((n, i) =>
      box.append(
        nodeEditor(
          n,
          (v) => (node.args[i] = v),
          "操作数 " + (i + 1),
          depth + 1,
          key + ".args." + i,
        ),
      ),
    );
  }
  if (kind === "aggregate") {
    box.append(
      field(
        "聚合算子",
        choose(
          node.aggregate,
          opNames("AGGREGATE"),
          (v) => (node.aggregate = v),
        ),
      ),
      paramsEditor("AGGREGATE", node.aggregate, node, key),
      nodeEditor(
        node.source,
        (v) => (node.source = v),
        "集合来源",
        depth + 1,
        key + ".source",
      ),
    );
  }
  if (kind === "object") {
    Object.entries(node.object).forEach(([name, n]) => {
      box.append(
        nodeEditor(
          n,
          (v) => (node.object[name] = v),
          "输出字段 " + name,
          depth + 1,
          key + ".object." + name,
        ),
        button(
          "删除字段 " + name,
          () => {
            dirty();
            delete node.object[name];
            render();
          },
          "compact danger",
        ),
      );
    });
    box.append(
      button(
        "＋ 添加投影字段",
        () => {
          const name = prompt("输出对象字段名", "field");
          if (!name) return;
          dirty();
          Object.defineProperty(node.object, name, {
            value: path("/" + escapePointer(name)),
            writable: true,
            enumerable: true,
            configurable: true,
          });
          render();
        },
        "compact",
      ),
    );
  }
  if (kind === "select") {
    box.append(
      nodeEditor(
        node.select.source,
        (v) => (node.select.source = v),
        "原始集合",
        depth + 1,
        key + ".select.source",
      ),
    );
    node.select.steps.forEach((s, i) => {
      const fieldName = s.operation === "FILTER" ? "predicate" : "value";
      box.append(
        el(
          "fieldset",
          {},
          el("legend", {}, "步骤 " + (i + 1)),
          choose(
            s.operation,
            [
              { value: "FILTER", label: "过滤" },
              { value: "PROJECT", label: "投影 / 映射" },
              { value: "FLATTEN", label: "展开子集合" },
            ],
            (v) => {
              s.operation = v;
              s[v === "FILTER" ? "predicate" : "value"] = path("");
            },
          ),
          nodeEditor(
            s[fieldName] || path(""),
            (v) => (s[fieldName] = v),
            s.operation === "FILTER" ? "布尔条件" : "当前项取值",
            depth + 1,
            key + ".steps." + i,
          ),
          button(
            "删除步骤",
            () => {
              dirty();
              node.select.steps.splice(i, 1);
              render();
            },
            "compact danger",
          ),
        ),
      );
    });
    box.append(
      button(
        "＋ 添加集合步骤",
        () => {
          dirty();
          node.select.steps.push({
            operation: "FILTER",
            predicate: { literal: true },
          });
          render();
        },
        "compact",
      ),
    );
  }
  if (kind !== "literal") {
    box.append(
      field(
        "结果转换（可选）",
        choose(
          node.transform || "NONE",
          [{ value: "NONE", label: "不转换" }, ...opNames("TRANSFORMER")],
          (v) => {
            if (v === "NONE") {
              delete node.transform;
              delete node.mapping;
            } else node.transform = v;
          },
        ),
      ),
    );
    if (node.transform)
      box.append(paramsEditor("TRANSFORMER", node.transform, node, key));
  }
  return box;
}

/** 可读摘要仅用于解释，真正执行始终使用服务器规则引擎。 */
function describe(n, depth = 0) {
  if (depth > 16) return "…";
  if (Object.hasOwn(n, "path"))
    return (
      (n.scope === "ROOT" ? "ROOT:" : "") +
      n.path +
      (n.transform ? " → " + operatorLabel("TRANSFORMER", n.transform) : "")
    );
  if (Object.hasOwn(n, "literal")) return JSON.stringify(n.literal);
  if (n.op)
    return (
      operatorLabel("EXPRESSION", n.op) +
      "(" +
      n.args.map((x) => describe(x, depth + 1)).join(", ") +
      ")"
    );
  if (n.aggregate)
    return operatorLabel("AGGREGATE", n.aggregate) + "(" + describe(n.source, depth + 1) + ")";
  if (n.select)
    return (
      describe(n.select.source, depth + 1) +
      " → " +
      n.select.steps.map((s) => s.operation).join(" → ")
    );
  if (n.object) return "映射对象 {" + Object.keys(n.object).join(", ") + "}";
  return "未配置";
}

export { ruleRoot, nodeEditor, describe };
