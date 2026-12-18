import { state } from "../../core/state.js";
import { managedWork } from "../../core/requests.js";
import {
  acceptDetail,
  management,
  saveRequest,
  sceneChange,
} from "../management/state.js";
import { sceneApi } from "../../api/scenes.js";
import { toast } from "../../shared/dom.js";

/** 先保存当前设计，再让平台按固定序号重新试算并原子发布。 */
/** 发布当前编辑内容：先保存，再由服务器读取同一序号草稿重新试算并原子发布。 */
async function publishManaged() {
  if (!state.preview?.valid) return;
  if (
    !confirm(
      "发布 " +
        state.design.plan.appId +
        " / " +
        state.design.plan.sceneId +
        " 的当前配置？\n规则内容变化时需使用新的计划标识。采集配置仍需更新到业务 SDK。",
    )
  )
    return;
  await managedWork(async () => {
    let detail = management.detail;
    if (!detail || management.savedRevision !== state.revision) {
      detail = await sceneApi.save(saveRequest());
      acceptDetail(detail);
    }
    detail = await sceneApi.publish(sceneChange(detail.scene));
    acceptDetail(detail);
    state.step = 3;
    toast(
      "配置已发布并保留历史。请从场景列表下载已发布 reconcile.json，更新业务 SDK。",
    );
  });
}

export { publishManaged };
