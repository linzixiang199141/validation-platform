import { createApp } from "vue";
import App from "./App.vue";
import "./styles.css";
/** 应用唯一入口；不导入旧版页面或在全局暴露管理操作。 */
createApp(App).mount("#app");
