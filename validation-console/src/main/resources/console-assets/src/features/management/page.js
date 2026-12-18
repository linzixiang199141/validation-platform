import { canReplace, management, resetManaged } from "./state.js";
import { renderManagedHeader } from "./header.js";
import { historyPage } from "../history/page.js";
import { field } from "../../shared/forms.js";
import { button, el, panel } from "../../shared/dom.js";
import { lifecycleLabels } from "../../core/labels.js";
import {
  changeScene,
  copyManaged,
  loadScenes,
  openManaged,
} from "./actions.js";
import { render } from "../../core/render-channel.js";
import { dirty, state } from "../../core/state.js";
import { demo } from "../templates/limit.js";
import { downloadScenes, viewPlan } from "../artifacts/actions.js";
import { showHistory } from "../history/actions.js";
import { artifactPanel } from "../artifacts/view.js";

/** 场景列表、筛选、选择与操作入口，通过actions调用业务行为。 */
/** 所有管理页采用相同分页列表与动作，不将样例正文加载到列表接口。 */
function renderManagement(main) {
  if (management.view === "editor") {
    renderManagedHeader(main);
    return false;
  }
  document.querySelector("#step-label").textContent = "配置中心";
  document.querySelector("#page-title").textContent =
    management.view === "history" ? "场景操作历史" : "应用与场景";
  document.querySelector("#page-description").textContent =
    "统一保存采集配置、比对规则和样例；草稿修改不会覆盖已发布内容。";
  document.querySelector("#type-badge").textContent = "平台统一管理";
  if (management.view === "history") {
    historyPage(main);
    return true;
  }
  const f = management.filters;
  const filter = (name, value, set) =>
    field(name, el("input", { value, oninput: (e) => set(e.target.value) }));
  const status = el(
    "select",
    { onchange: (e) => (f.status = e.target.value) },
    el("option", { value: "" }, "全部状态"),
    Object.entries(lifecycleLabels).map(([v, label]) =>
      el("option", { value: v }, label),
    ),
  );
  status.value = f.status;
  main.append(
    panel(
      "查找场景",
      el(
        "div",
        { class: "grid three" },
        filter("应用标识（精确）", f.appId, (v) => (f.appId = v)),
        filter("场景标识（精确）", f.sceneId, (v) => (f.sceneId = v)),
        field("平台接收状态", status),
      ),
      el(
        "div",
        { class: "actions" },
        button("查询", () => loadScenes(null)),
        el("a", { href: "/studio-vue", target: "_blank", rel: "noopener" }, "快速接入向导（Vue 工作台）"),
        button("继续编辑当前草稿", () => {
          management.view = "editor";
          render();
        }),
        button("新建场景", () => {
          if (!canReplace()) return;
          resetManaged();
          state.design = demo();
          state.design.plan.sceneId = "";
          state.design.plan.planId = "";
          state.invalid.clear();
          dirty();
          state.step = 0;
          render();
        }),
      ),
    ),
  );
  main.append(
    panel(
      "已保存场景",
      el(
        "p",
        { class: "hint" },
        "暂停／下线阻止新对账实例，已接收实例继续补齐和比对。当前运行的 SDK 仍使用其本地配置；下载暂停／下线场景时，该场景采样比例设为 0。",
      ),
      el(
        "div",
        { class: "actions" },
        field(
          "实际生产者（多生产者时必填）",
          el("input", {
            value: management.producer,
            placeholder: "例如 trade-source",
            oninput: (e) => (management.producer = e.target.value),
          }),
        ),
        button("合并下载选中场景", () =>
          downloadScenes([...management.selected.values()]),
        ),
      ),
      el(
        "div",
        { class: "overflow" },
        el(
          "table",
          {},
          el(
            "thead",
            {},
            el(
              "tr",
              {},
              [
                "选择",
                "应用 / 场景",
                "名称 / 负责人",
                "平台状态",
                "已发布计划",
                "更新时间",
                "操作",
              ].map((t) => el("th", {}, t)),
            ),
          ),
          el(
            "tbody",
            {},
            management.rows.map((row) =>
              el(
                "tr",
                {},
                el(
                  "td",
                  {},
                  el("input", {
                    type: "checkbox",
                    checked: management.selected.has(row.sceneKey),
                    disabled: !row.publishedKey,
                    "aria-label": "选择 " + row.sceneId,
                    onchange: (e) => {
                      if (e.target.checked)
                        management.selected.set(row.sceneKey, row);
                      else management.selected.delete(row.sceneKey);
                    },
                  }),
                ),
                el("td", {}, row.appId, el("br"), row.sceneId),
                el("td", {}, row.title || "—", el("br"), row.owner || "—"),
                el("td", {}, lifecycleLabels[row.status]),
                el("td", {}, row.publishedPlanId || "未发布"),
                el("td", {}, new Date(row.updatedAt).toLocaleString()),
                el(
                  "td",
                  {},
                  el(
                    "div",
                    { class: "actions" },
                    button("打开", () => openManaged(row), "compact"),
                    button("复制为新场景", () => copyManaged(row), "compact"),
                    button("历史", () => showHistory(row), "compact"),
                    row.publishedKey
                      ? button(
                          "下载采集配置",
                          () => downloadScenes([row]),
                          "compact",
                        )
                      : null,
                    row.publishedKey
                      ? button("查看规则", () => viewPlan(row), "compact")
                      : null,
                    row.status === "ACTIVE"
                      ? button(
                          "暂停",
                          () => changeScene(row, "PAUSED"),
                          "compact",
                        )
                      : null,
                    row.status === "PAUSED"
                      ? button(
                          "恢复接收",
                          () => changeScene(row, "ACTIVE"),
                          "compact",
                        )
                      : null,
                    row.status !== "OFFLINE"
                      ? button(
                          "下线",
                          () => changeScene(row, "OFFLINE"),
                          "compact danger",
                        )
                      : null,
                  ),
                ),
              ),
            ),
          ),
        ),
      ),
      !management.rows.length
        ? el(
            "p",
            { class: "empty" },
            "没有匹配的已保存场景。可载入示例、导入草稿或新建场景后保存。",
          )
        : null,
      el(
        "div",
        { class: "actions" },
        button("首页", () => loadScenes(null)),
        el(
          "button",
          {
            disabled: !management.next,
            onclick: () => loadScenes(management.next),
          },
          "下一页",
        ),
      ),
    ),
  );
  if (management.artifact) main.append(artifactPanel());
  return true;
}

export { renderManagement };
