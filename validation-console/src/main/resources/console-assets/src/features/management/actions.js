import { managedWork } from "../../core/requests.js";
import { sceneApi } from "../../api/scenes.js";
import {
  acceptDetail,
  canReplace,
  management,
  saveRequest,
  sceneChange,
} from "./state.js";
import { state } from "../../core/state.js";
import { toast } from "../../shared/dom.js";
import { lifecycleLabels } from "../../core/labels.js";

/** 场景查询、打开、保存、复制及生命周期变更，不构建页面。 */
/** 拉取一页轻量场景列表；跨页选择保留，重新查询时清空。 */
async function loadScenes(after) {
  await managedWork(async () => {
    const page = await sceneApi.list({
      ...management.filters,
      after,
      limit: 20,
    });
    management.rows = page.items;
    management.next = page.next;
    management.after = after;
    management.view = "list";
    management.artifact = null;
    if (!after) management.selected.clear();
  });
}

/** 进入列表不替换当前编辑草稿。 */
function showScenes() {
  return loadScenes(null);
}

/** 打开平台内容；替换之前确认未保存编辑。 */
async function openManaged(row) {
  if (!canReplace()) return;
  await managedWork(async () => {
    acceptDetail(
      await sceneApi.get({ appId: row.appId, sceneId: row.sceneId }),
    );
    state.step = 0;
    toast("已读取平台保存的草稿与样例");
  });
}

/** 只保存设计，不要求规则已通过试算。 */
async function saveManaged() {
  await managedWork(async () => {
    const result = await sceneApi.save(saveRequest());
    acceptDetail(result);
    toast("采集配置、比对规则和样例已保存到平台；尚未发布的修改不影响线上规则");
  });
}

/** 显式复制目标；后端生成新的采集点标识，方法签名和生产者仍需使用者确认。 */
async function copyManaged(row) {
  if (!canReplace()) return;
  const app = prompt("新场景的归属应用", row.appId);
  if (!app) return;
  const scene = prompt("新场景标识", row.sceneId + "_COPY");
  if (!scene) return;
  const plan = prompt(
    "新规则计划标识",
    (row.publishedPlanId || "plan") + "_COPY",
  );
  if (!plan) return;
  await managedWork(async () => {
    acceptDetail(
      await sceneApi.copy({
        ...sceneChange(row),
        targetAppId: app,
        targetSceneId: scene,
        targetPlanId: plan,
        title: (row.title || row.sceneId) + "（副本）",
      }),
    );
    state.step = 0;
    toast(
      "已复制为新草稿。请确认生产者身份、采集方法与新的采集点标识，再试算发布。",
    );
  });
}

/** 平台状态变更使用列表读取序号，过期时409并要求刷新。 */
async function changeScene(row, status) {
  const note = prompt(
    (status === "OFFLINE"
      ? "下线后场景只读，不能直接恢复；可以复制为新场景。"
      : "平台接收状态改为 " + lifecycleLabels[status] + "。") +
      "\n已接收实例继续处理，业务侧 SDK 不会自动同步。\n请输入操作说明：",
    "",
  );
  if (note === null) return;
  await managedWork(async () => {
    const result = await sceneApi.state({ ...sceneChange(row), status, note });
    const index = management.rows.findIndex((r) => r.sceneKey === row.sceneKey);
    if (index >= 0) management.rows[index] = result.scene;
    if (management.selected.has(row.sceneKey))
      management.selected.set(row.sceneKey, result.scene);
    // 编辑中的草稿不被状态响应覆盖；随后保存会通过409提示重新打开。
    toast(
      "平台状态已更新：" +
        lifecycleLabels[result.scene.status] +
        "。SDK 本地配置未自动改变。",
    );
  });
}

export {
  loadScenes,
  showScenes,
  openManaged,
  saveManaged,
  copyManaged,
  changeScene,
};
