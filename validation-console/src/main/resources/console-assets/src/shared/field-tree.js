import { button, el, toast } from "./dom.js";
import { escapePointer, flattenFields } from "./json.js";
import { field, textInput } from "./forms.js";

/** 样例字段浏览与路径选择；通过JSON Pointer定位嵌套字段。 */
/** 嵌套字段浏览器，点击复制路径；不执行样例内的任何代码。 */
function fieldTree(value) {
  const box = el("div", { class: "tree" });
  function visit(v, p, name, depth) {
    if (depth > 12) return el("span", {}, "…");
    if (v && typeof v === "object") {
      return el(
        "details",
        { open: depth < 2 },
        el(
          "summary",
          {},
          name + " · " + (Array.isArray(v) ? "数组 " + v.length : "对象"),
        ),
        button(p || "根路径", () => copyText(p), "compact"),
        Object.keys(v)
          .slice(0, 30)
          .map((k) => visit(v[k], p + "/" + escapePointer(k), k, depth + 1)),
      );
    }
    return el(
      "div",
      {},
      button(name, () => copyText(p), "compact"),
      el("span", { class: "value" }, String(v).slice(0, 100)),
    );
  }
  box.append(visit(value, "", "根", 0));
  return box;
}

async function copyText(s) {
  try {
    await navigator.clipboard.writeText(s);
    toast("已复制路径：" + s);
  } catch (e) {
    toast("路径：" + s);
  }
}

/** 采集路径字段支持从原始样例中选择，也允许手工填写。 */
function pathInput(value, set, root, relative = false) {
  const listId = "paths-" + ++field.serial,
    n = el("div", {}, textInput(value, set, { list: listId })),
    list = el("datalist", { id: listId });
  const fields = flattenFields(root);
  if (relative) {
    const objects = fields
      .filter((f) => f.value && typeof f.value === "object")
      .slice(0, 60);
    objects.forEach((f) =>
      flattenFields(f.value)
        .slice(0, 100)
        .forEach((x) => fields.push({ ...x, type: "元素候选 · " + x.type })),
    );
  }
  const seen = new Set();
  fields.slice(0, 6000).forEach((f) => {
    if (seen.has(f.path)) return;
    seen.add(f.path);
    list.append(el("option", { value: f.path }, f.type));
  });
  n.append(list);
  return n;
}

export { fieldTree, copyText, pathInput };
