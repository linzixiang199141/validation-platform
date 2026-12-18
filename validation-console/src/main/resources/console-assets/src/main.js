import { installRenderer, render } from "./core/render-channel.js";
import { renderDirtyState, renderPage } from "./router.js";
import { dirty, state } from "./core/state.js";
import { collectionDemo, demo } from "./features/templates/limit.js";
import { connect } from "./core/auth.js";
import {
  canReplace,
  management,
  resetManaged,
} from "./features/management/state.js";
import { toast } from "./shared/dom.js";
import { download } from "./shared/files.js";
import { showScenes } from "./features/management/actions.js";

/** 唯一启动入口：注册渲染通道、绑定页面事件和初始化本地草稿。 */
installRenderer(renderPage, renderDirtyState);
state.design = demo();
document.querySelector("#connect").addEventListener("click", connect);
document.querySelector("#token").addEventListener("keydown", (e) => {
  if (e.key === "Enter") connect();
});
document.querySelector("#load-demo").addEventListener("click", () => {
  if (!confirm("载入限额限次示例将替换当前未导出的草稿。是否继续？")) return;
  if (state.busy) return;
  resetManaged();
  dirty();
  state.invalid.clear();
  state.design = demo();
  render();
});
document.querySelector("#load-collection").addEventListener("click", () => {
  if (!confirm("载入集合示例将替换当前未导出的草稿。是否继续？")) return;
  if (state.busy) return;
  resetManaged();
  dirty();
  state.invalid.clear();
  state.design = collectionDemo();
  render();
});
document.querySelector("#save").addEventListener("click", () => {
  if (state.invalid.size) return toast("请先修复无效 JSON");
  download("validation-design.json", state.design);
});
document
  .querySelector("#import")
  .addEventListener("click", () =>
    document.querySelector("#import-file").click(),
  );
document.querySelector("#import-file").addEventListener("change", async (e) => {
  const f = e.target.files[0];
  if (!f || state.busy) return;
  if (!canReplace()) {
    e.target.value = "";
    return;
  }
  try {
    if (f.size > 1024 * 1024) throw Error("草稿不能超过 1 MiB");
    const d = JSON.parse(await f.text());
    if (
      !d.plan ||
      !Array.isArray(d.points) ||
      !d.plan.executors ||
      !Array.isArray(d.plan.checks) ||
      !Array.isArray(d.fixtures)
    )
      throw Error("不是工作台草稿，请导入 validation-design.json");
    resetManaged();
    dirty();
    state.invalid.clear();
    state.design = d;
    render();
    toast("草稿已导入，请保存到平台并重新试算");
  } catch (err) {
    toast(err.message);
  } finally {
    e.target.value = "";
  }
});
document.querySelector("#scene-list").addEventListener("click", showScenes);
window.addEventListener("beforeunload", (e) => {
  if (management.savedRevision !== state.revision) {
    e.preventDefault();
    e.returnValue = "";
  }
});
render();
