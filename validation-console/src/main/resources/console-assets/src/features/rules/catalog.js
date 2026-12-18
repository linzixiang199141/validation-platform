import { state } from "../../core/state.js";
import { el } from "../../shared/dom.js";
import {
  field,
  jsonInput,
  numberInput,
  textInput,
} from "../../shared/forms.js";

/** 消费后端实际算子目录，按元数据提供算子和参数编辑。 */
/** 根据真实目录列出算子，空目录时提示连接平台。 */
function opNames(category) {
  return state.catalog
    ? state.catalog.operators
        .filter((o) => o.category === category)
        .map((o) => ({
          value: o.name,
          label: catalogLabel(o),
        }))
    : [];
}

/** 算子专属参数由目录驱动；保留对象/数组参数的 JSON 编辑入口。 */
function paramsEditor(category, name, options, key) {
  const box = el("div", { class: "grid" });
  const def = state.catalog?.operators.find(
    (o) => o.category === category && o.name === name,
  );
  if (!def) return box;
  box.append(el("p", { class: "full hint" }, def.description));
  def.parameters.forEach((p) => {
    const value = options[p.name];
    let input;
    if (p.type === "NUMBER")
      input = numberInput(value, (v) => (options[p.name] = v));
    else if (p.type === "OBJECT")
      input = jsonInput(
        value || {},
        (v) => (options[p.name] = v),
        key + "." + p.name,
      );
    else input = textInput(value ?? "", (v) => (options[p.name] = v));
    box.append(field(catalogLabel(p) + (p.required ? " *" : ""), input, p.description));
  });
  return box;
}

/** 后端目录统一管理中文名称，规则始终保存原编码。 */
function catalogLabel(item) {
  const title = item.displayName?.trim();
  return title && title !== item.name
    ? `${title}（${item.name}）`
    : `${item.name}（未提供中文名称）`;
}

/** 摘要也按类别查目录，避免不同类别的同名算子展示串用。 */
function operatorLabel(category, name) {
  const definition = state.catalog?.operators.find(
    (o) => o.category === category && o.name === name,
  );
  return definition ? catalogLabel(definition) : (name || "未配置算子");
}

export { opNames, paramsEditor, operatorLabel };
