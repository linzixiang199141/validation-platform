import { post } from "../core/http.js";

/** 场景管理API；身份、revision和冻结产物语义由服务器校验。 */
const sceneApi = {
  /** 分页读取场景摘要。 */ list: (request) =>
    post("/designer/scenes/list", request),
  /** 打开已保存的完整草稿。 */ get: (request) =>
    post("/designer/scenes/get", request),
  /** 带并发序号保存草稿。 */ save: (request) =>
    post("/designer/scenes/save", request),
  /** 重新试算并原子发布。 */ publish: (request) =>
    post("/designer/scenes/publish", request),
  /** 复制到新场景。 */ copy: (request) =>
    post("/designer/scenes/copy", request),
  /** 暂停恢复或下线。 */ state: (request) =>
    post("/designer/scenes/state", request),
  /** 分页读取操作历史。 */ history: (request) =>
    post("/designer/scenes/history", request),
  /** 读取历史设计和产物。 */ historical: (request) =>
    post("/designer/scenes/historical", request),
  /** 恢复历史为草稿。 */ restore: (request) =>
    post("/designer/scenes/restore", request),
  /** 按生产者合并已发布采集配置。 */ download: (request) =>
    post("/designer/scenes/download", request),
  /** 读取已发布规则计划。 */ plan: (request) =>
    post("/designer/scenes/plan", request),
};

export { sceneApi };
