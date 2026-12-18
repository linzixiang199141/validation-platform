import { management } from "./state.js";
import { button, el, panel } from "../../shared/dom.js";
import { saveManaged, showScenes } from "./actions.js";
import { state } from "../../core/state.js";
import { downloadScenes } from "../artifacts/actions.js";
import { showHistory } from "../history/actions.js";
import { field, textInput } from "../../shared/forms.js";
import { lifecycleLabels } from "../../core/labels.js";

/** 编辑页元数据与保存状态；提供管理操作入口。 */
/** 场景编辑页显示元数据及保存状态，已保存的应用/场景不可原地改名。 */
function renderManagedHeader(main) {
  const row = management.detail?.scene,
    offline = row?.status === "OFFLINE";
  main.append(
    panel(
      "平台配置管理",
      el(
        "div",
        { class: "actions" },
        button("返回场景列表", showScenes),
        el("a", { href: "/studio-vue", target: "_blank", rel: "noopener" }, "快速接入向导（Vue 工作台）"),
        el(
          "button",
          {
            class: "primary",
            disabled: offline || state.busy,
            onclick: saveManaged,
          },
          "保存草稿到平台",
        ),
        row ? button("下载已发布采集配置", () => downloadScenes([row])) : null,
        row ? button("操作历史", () => showHistory(row)) : null,
      ),
      el(
        "div",
        { class: "grid three" },
        field(
          "场景名称",
          textInput(management.meta.title, (v) => (management.meta.title = v)),
        ),
        field(
          "负责人",
          textInput(management.meta.owner, (v) => (management.meta.owner = v)),
        ),
        field(
          "用途说明",
          textInput(
            management.meta.description,
            (v) => (management.meta.description = v),
          ),
        ),
      ),
      el(
        "p",
        { id: "managed-save-state", class: "hint" },
        row
          ? row.appId +
              " / " +
              row.sceneId +
              " · " +
              lifecycleLabels[row.status] +
              " · " +
              (management.savedRevision === state.revision
                ? "当前编辑已保存"
                : "有未保存修改") +
              (management.detail.unpublishedChanges
                ? " · 有未发布配置"
                : " · 草稿与已发布内容一致")
          : "尚未保存到平台",
      ),
      el(
        "p",
        { class: "hint" },
        "保存包含采集定义、比对规则和脱敏样例。发布后，规则在平台执行；reconcile.json 仍需手动加载到业务 SDK。平台不跟踪 SDK 部署状态。",
      ),
    ),
  );
}

export { renderManagedHeader };
