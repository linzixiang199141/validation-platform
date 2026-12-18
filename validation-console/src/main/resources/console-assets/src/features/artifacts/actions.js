import { managedWork } from "../../core/requests.js";
import { sceneApi } from "../../api/scenes.js";
import { management } from "../management/state.js";
import { download } from "../../shared/files.js";
import { toast } from "../../shared/dom.js";

/** 读取已发布采集配置或规则，处理合并下载及生产者筛选。 */
/** 从服务端冻结产物下载，不能用当前未发布编辑覆盖它。 */
async function downloadScenes(rows) {
  await managedWork(async () => {
    if (!rows.length) throw Error("请先选择已发布场景");
    const result = await sceneApi.download({
      scenes: rows.map((r) => ({ appId: r.appId, sceneId: r.sceneId })),
      producer: management.producer.trim() || null,
    });
    management.artifact = {
      name: "reconcile.json",
      value: result.reconcile,
      title: "已发布采集配置",
      message: result.message,
    };
    download("reconcile.json", result.reconcile);
    toast(result.message);
  });
}

/** 查看已发布平台规则并提供复制、下载；不会取当前草稿冒充已发布配置。 */
async function viewPlan(row) {
  await managedWork(async () => {
    management.artifact = {
      name: "plan.json",
      value: await sceneApi.plan({ appId: row.appId, sceneId: row.sceneId }),
      title: "已发布规则 · " + row.sceneId,
      message: "规则由平台执行，业务 SDK 只加载采集配置。",
    };
  });
}

export { downloadScenes, viewPlan };
