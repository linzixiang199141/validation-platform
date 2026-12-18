import { managedWork } from "../../core/requests.js";
import { sceneApi } from "../../api/scenes.js";
import {
  acceptDetail,
  canReplace,
  management,
  sceneChange,
} from "../management/state.js";
import { state } from "../../core/state.js";
import { toast } from "../../shared/dom.js";

/** 历史分页、查看和恢复；恢复仅改变草稿。 */
/** 历史按序号向后分页，历史样例只在用户打开某条记录后读取。 */
async function showHistory(row, before) {
  await managedWork(async () => {
    const [detail, rows] = await Promise.all([
      sceneApi.get({ appId: row.appId, sceneId: row.sceneId }),
      sceneApi.history({
        appId: row.appId,
        sceneId: row.sceneId,
        before: before || Number.MAX_SAFE_INTEGER,
        limit: 20,
      }),
    ]);
    management.historyScene = detail.scene;
    management.history = rows;
    management.historyBefore =
      rows.length === 20 ? rows[rows.length - 1].revision : null;
    management.view = "history";
    management.artifact = null;
  });
}

/** 历史恢复只改草稿，发布动作必须再次执行。 */
async function restoreManaged(h) {
  if (
    !canReplace() ||
    !confirm(
      "将历史序号 " +
        h.revision +
        " 恢复到草稿？已发布配置和平台接收状态保持当前值。",
    )
  )
    return;
  await managedWork(async () => {
    acceptDetail(
      await sceneApi.restore({
        ...sceneChange(management.historyScene),
        historyRevision: h.revision,
        note: "从历史 " + h.revision + " 恢复草稿",
      }),
    );
    state.step = 0;
    toast("历史已恢复到草稿，未执行发布");
  });
}

/** 查看完整历史设计，冻结SDK产物只有发布快照才存在。 */
async function inspectHistory(h) {
  await managedWork(async () => {
    const result = await sceneApi.historical({
      ...sceneChange(management.historyScene),
      historyRevision: h.revision,
    });
    management.artifact = {
      name: "historical-design-" + h.revision + ".json",
      value: result.design,
      title: "历史设计 · " + h.revision,
      message: result.message,
    };
  });
}

export { showHistory, restoreManaged, inspectHistory };
