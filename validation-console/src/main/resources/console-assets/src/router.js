import { descriptions, labels, steps } from "./core/labels.js";
import { button } from "./shared/dom.js";
import { state } from "./core/state.js";
import { management } from "./features/management/state.js";
import { renderManagement } from "./features/management/page.js";
import { scenePage } from "./features/scene/page.js";
import { capturePage } from "./features/capture/page.js";
import { rulesPage } from "./features/rules/page.js";
import { previewPage } from "./features/preview/page.js";

/** 页面装配层。只在这里组合功能页面；功能模块不会反向导入路由。 */
/** 页面路由只切换编辑区域，不修改草稿。 */
function renderPage() {
  const nav = document.querySelector("#nav");
  nav.replaceChildren(
    ...steps.map((s, i) =>
      button(
        String(i + 1).padStart(2, "0") + "  " + s,
        () => {
          if (state.busy) return;
          management.view = "editor";
          state.step = i;
          renderPage();
        },
        state.step === i ? "active" : "",
      ),
    ),
  );
  document.querySelector("#step-label").textContent =
    "STEP 0" + (state.step + 1);
  document.querySelector("#page-title").textContent = steps[state.step];
  document.querySelector("#page-description").textContent =
    descriptions[state.step];
  document.querySelector("#type-badge").textContent =
    labels[state.design.plan.validationType];
  const main = document.querySelector("#content");
  main.replaceChildren();
  if (!renderManagement(main))
    [scenePage, capturePage, rulesPage, previewPage][state.step](main);
  lockManagedUi();
}
/** 禁止请求执行过程中输入，避免旧异步响应覆盖新编辑；下线仅禁用编辑区域。 */
function lockManagedUi() {
  document.querySelector("#content").inert = state.busy;
  document
    .querySelectorAll(".sidebar button,.sidebar input,.auth button,.auth input")
    .forEach((n) => (n.disabled = state.busy));
  if (management.view === "editor" && management.detail) {
    document
      .querySelectorAll("#content input[data-identity]")
      .forEach((n) => (n.disabled = true));
    if (management.detail.scene.status === "OFFLINE")
      document
        .querySelectorAll(
          "#content input,#content select,#content textarea,#publish-plan",
        )
        .forEach((n) => (n.disabled = true));
  }
}
/** 更新编辑状态文案及发布按钮，不重建当前表单。 */
function renderDirtyState() {
  const hint = document.querySelector("#managed-save-state");
  if (hint) hint.textContent = "有未保存修改；保存草稿后才会进入平台历史。";
  const button = document.querySelector("#publish-plan");
  if (button) button.disabled = true;
}

export { renderPage, lockManagedUi, renderDirtyState };
