import { management } from "../management/state.js";
import { button, el, panel } from "../../shared/dom.js";
import { copyJson, download } from "../../shared/files.js";

/** 以纯文本展示冻结配置，提供复制与下载。 */
/** 冻结产物可读预览，内容按文本渲染，禁止将脚本解释成HTML。 */
function artifactPanel() {
  const a = management.artifact;
  return panel(
    a.title,
    el("p", { class: "hint" }, a.message),
    el(
      "div",
      { class: "actions" },
      button("复制 JSON", () => copyJson(a.value)),
      button("下载 JSON", () => download(a.name, a.value)),
    ),
    el("pre", { class: "code" }, JSON.stringify(a.value, null, 2)),
  );
}

export { artifactPanel };
