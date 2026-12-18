import { management } from "../management/state.js";
import { button, el, panel } from "../../shared/dom.js";
import { openManaged, showScenes } from "../management/actions.js";
import { lifecycleLabels } from "../../core/labels.js";
import { inspectHistory, restoreManaged, showHistory } from "./actions.js";
import { artifactPanel } from "../artifacts/view.js";

/** 操作历史列表与恢复入口，不负责发送HTTP请求。 */
/** 历史页包含实际操作者、说明、时间和恢复入口。 */
function historyPage(main) {
  const row = management.historyScene;
  main.append(
    panel(
      row.appId + " / " + row.sceneId,
      el(
        "div",
        { class: "actions" },
        button("返回场景列表", showScenes),
        button("打开当前草稿", () => openManaged(row)),
      ),
      el(
        "p",
        { class: "hint" },
        "历史恢复仅影响草稿。发布记录保留采集配置和规则；下线场景仅支持查看与复制。",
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
              ["序号", "操作", "状态", "操作者", "说明", "时间", "操作"].map(
                (t) => el("th", {}, t),
              ),
            ),
          ),
          el(
            "tbody",
            {},
            management.history.map((h) =>
              el(
                "tr",
                {},
                el("td", {}, h.revision),
                el("td", {}, h.operation),
                el("td", {}, lifecycleLabels[h.status]),
                el("td", {}, h.actor),
                el("td", {}, h.note || "—"),
                el("td", {}, new Date(h.createdAt).toLocaleString()),
                el(
                  "td",
                  {},
                  button("查看 / 下载", () => inspectHistory(h), "compact"),
                  row.status !== "OFFLINE"
                    ? button("恢复为草稿", () => restoreManaged(h), "compact")
                    : null,
                ),
              ),
            ),
          ),
        ),
      ),
      el(
        "div",
        { class: "actions" },
        button("最近记录", () => showHistory(row)),
        el(
          "button",
          {
            disabled: !management.historyBefore,
            onclick: () => showHistory(row, management.historyBefore),
          },
          "更早记录",
        ),
      ),
    ),
  );
  if (management.artifact) main.append(artifactPanel());
}

export { historyPage };
