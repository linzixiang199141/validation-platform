import { el, toast } from "./dom.js";
import { dirty, state } from "../core/state.js";
import { render } from "../core/render-channel.js";
import { labels } from "../core/labels.js";
import { parseSample } from "./json.js";

/** 可复用表单控件；变更使试算失效，非法JSON保留原始输入。 */
/** 文本框封装，变更同步草稿并使旧试算失效。 */
function textInput(value, set, options = {}) {
  return el("input", {
    value: value ?? "",
    ...options,
    oninput: (e) => {
      dirty();
      set(e.target.value);
    },
  });
}

/** 数字配置输入只用于计数、比例和超时，业务金额从样例字符串读取。 */
function numberInput(value, set, min, max) {
  return textInput(value, (v) => set(Number(v)), {
    type: "number",
    min,
    max,
    step: "any",
  });
}

/** 选择器保持显式值，修改节点类型后重新构建局部编辑器。 */
function choose(value, choices, set) {
  const n = el("select", {
    onchange: (e) => {
      dirty();
      set(e.target.value);
      render();
    },
  });
  choices.forEach((x) => {
    const a = typeof x === "string" ? { value: x, label: labels[x] || x } : x;
    n.append(el("option", { value: a.value, disabled: a.disabled }, a.label));
  });
  n.value = value;
  return n;
}

/** 字段包装，标签与表单控件显式关联。 */
function field(name, input, hint) {
  const id = "field-" + ++field.serial;
  const control = input.matches("input,select,textarea")
    ? input
    : input.querySelector("input,select,textarea");
  if (control) control.id = control.id || id;
  return el(
    "div",
    { class: "field" },
    el("label", { for: control ? control.id : id }, name),
    input,
    hint ? el("small", { class: "hint" }, hint) : null,
  );
}

/** JSON 编辑器用于样例、常量和字典参数；非法编辑会阻断导出、试算和发布。 */
function jsonInput(value, set, key, sample = false) {
  const n = el("textarea", {
    rows: 7,
    value: state.invalid.get(key)?.text ?? JSON.stringify(value, null, 2),
    "aria-label": key,
  });
  n.addEventListener("input", () => {
    dirty();
    try {
      set((sample ? parseSample : JSON.parse)(n.value));
      state.invalid.delete(key);
      n.setCustomValidity("");
    } catch (e) {
      state.invalid.set(key, { message: e.message, text: n.value });
      n.setCustomValidity(e.message);
    }
  });
  n.addEventListener("blur", () => {
    if (state.invalid.has(key))
      toast(key + "：" + state.invalid.get(key).message);
  });
  return n;
}

field.serial = 0;

export { textInput, numberInput, choose, field, jsonInput };
