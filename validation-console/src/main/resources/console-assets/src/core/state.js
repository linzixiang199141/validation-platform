import { signalDirty } from "./render-channel.js";

/** 编辑器会话状态，令牌只存内存。组件通过显式导入共享，不挂到window。 */
/** 工作台状态：令牌不持久化，草稿和样例由用户主动保存到平台或导出到文件。 */
const state = {
  /** 当前编辑步骤下标。 */
  step: 0,
  /** 后端返回的实际算子与执行方式目录。 */
  catalog: null,
  /** 当前会话认证令牌，不写入磁盘或导出文件。 */
  token: "",
  /** 正在编辑的完整设计草稿。 */
  design: null,
  /** 当前草稿的后端试算报告；编辑后立即失效。 */
  preview: null,
  /** 本地编辑计数，用于识别过期试算响应。 */
  revision: 0,
  /** 是否正在处理需要冻结编辑的异步操作。 */
  busy: false,
  /** 未通过JSON解析的输入及其原始文本。 */
  invalid: new Map(),
};

/** 请求前检查所有编辑框，避免非法文本时提交上次解析成功的旧值。 */
function assertEditable() {
  if (state.invalid.size)
    throw Error("请先修复 JSON：" + [...state.invalid.keys()].join("、"));
  if (!state.catalog) throw Error("请先连接平台");
}

/** 当前编辑立即使旧试算失效；DOM提示由入口注册的监听器更新。 */
function dirty() {
  state.revision++;
  state.preview = null;
  signalDirty();
}

export { state, assertEditable, dirty };
