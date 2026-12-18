import { dirty, state } from "../../core/state.js";
import { copy } from "../../shared/json.js";

/** 场景列表和草稿元数据；服务端revision与本地编辑计数分开。 */
/** 场景管理界面状态；令牌仍仅在主页面内存中，服务端序号与本地编辑计数分离。 */
const management = {
  /** 当前管理视图：editor、list或history。 */
  view: "editor",
  /** 打开场景的服务器视图，包含并发控制序号。 */
  detail: null,
  /** 当前编辑的名称、负责人和用途说明。 */
  meta: { title: "", owner: "", description: "" },
  /** 最近保存成功时的本地编辑计数。 */
  savedRevision: -1,
  /** 当前页的轻量场景摘要。 */
  rows: [],
  /** 服务端返回的下一页游标。 */
  next: null,
  /** 当前列表请求使用的游标。 */
  after: null,
  /** 应用、场景及生命周期筛选条件。 */
  filters: { appId: "", sceneId: "", status: "" },
  /** 跨页勾选场景，按场景主键去重。 */
  selected: new Map(),
  /** 当前页的场景操作记录。 */
  history: [],
  /** 历史记录所属场景及最新并发序号。 */
  historyScene: null,
  /** 历史下一页的起始序号。 */
  historyBefore: null,
  /** 导出采集配置的实际生产者身份。 */
  producer: "",
  /** 当前展示的冻结配置或历史设计。 */
  artifact: null,
};

/** 新建、导入或载入模板时清除旧场景身份，防止将模板覆盖到正在编辑的另一场景。 */
function resetManaged() {
  management.detail = null;
  management.meta = { title: "", owner: "", description: "" };
  management.savedRevision = -1;
  management.view = "editor";
}

/** 确认替换本地未保存修改；切换步骤或列表不丢弃当前编辑。 */
function canReplace() {
  return (
    state.revision === management.savedRevision ||
    confirm("当前草稿有未保存修改。继续将替换这些修改，是否继续？")
  );
}

/** 返回管理对象的明确定位和并发序号。 */
function sceneChange(row) {
  return {
    appId: row.appId,
    sceneId: row.sceneId,
    expectedRevision: row.revision,
  };
}

/** 接受保存/打开的完整响应，始终以服务端最新序号作为下一次写入条件。 */
function acceptDetail(detail) {
  management.detail = detail;
  management.meta = {
    title: detail.scene.title || "",
    owner: detail.scene.owner || "",
    description: detail.scene.description || "",
  };
  state.design = detail.design;
  state.invalid.clear();
  dirty();
  management.savedRevision = state.revision;
  management.view = "editor";
}

/** 构造明确的保存目标；服务端同时校验目标与草稿内标识一致。 */
function saveRequest() {
  const p = state.design.plan;
  return {
    appId: p.appId,
    sceneId: p.sceneId,
    expectedRevision: management.detail?.scene.revision || 0,
    design: copy(state.design),
    ...management.meta,
  };
}

export {
  management,
  resetManaged,
  canReplace,
  sceneChange,
  acceptDetail,
  saveRequest,
};
