import { assertEditable, state } from "../../core/state.js";
import { render } from "../../core/render-channel.js";
import { designerApi } from "../../api/designer.js";
import { toast } from "../../shared/dom.js";

/** 请求后端真实试算，将结果绑定当前本地编辑序号。 */
/** 真实服务端试算，响应绑定当前草稿修订，过期响应不会恢复发布按钮。 */
async function preview() {
  try {
    assertEditable();
    if (state.busy) return;
    state.busy = true;
    state.preview = null;
    const rev = state.revision;
    render();
    const result = await designerApi.preview(state.design);
    if (rev !== state.revision) {
      toast("草稿已变化，已丢弃旧试算结果");
      return;
    }
    state.preview = result;
    toast(
      result.valid
        ? "配置生成完成，请检查样例结果"
        : "配置存在错误，请查看试算报告",
    );
  } catch (e) {
    toast(e.message);
  } finally {
    state.busy = false;
    render();
  }
}

export { preview };
