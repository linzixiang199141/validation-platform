import { state } from "./state.js";
import { designerApi } from "../api/designer.js";
import { render } from "./render-channel.js";
import { toast } from "../shared/dom.js";

/** 管理员连接动作，加载实际目录；令牌只保存在当前会话。 */
/** 获取实际算子和执行方式目录，不使用伪造的已部署能力。 */
async function connect() {
  state.token = document.querySelector("#token").value.trim();
  try {
    state.catalog = await designerApi.catalog();
    document.querySelector("#connection").textContent = "已连接";
    render();
    toast("已加载 " + state.catalog.operators.length + " 个算子");
  } catch (e) {
    state.catalog = null;
    document.querySelector("#connection").textContent = "连接失败";
    toast(e.message);
    render();
  }
}

export { connect };
