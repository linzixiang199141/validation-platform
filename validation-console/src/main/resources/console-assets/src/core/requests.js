import { assertEditable, state } from "./state.js";
import { render } from "./render-channel.js";
import { toast } from "../shared/dom.js";

/** 异步操作守卫：保护编辑状态，统一错误提示，结束后刷新视图。 */
/** 管理请求期间冻结编辑，避免保存响应覆盖用户后续输入；异常保留本地草稿。 */
async function managedWork(action) {
  if (state.busy) return;
  try {
    assertEditable();
    state.busy = true;
    render();
    await action();
  } catch (e) {
    toast(e.message);
  } finally {
    state.busy = false;
    render();
  }
}

export { managedWork };
