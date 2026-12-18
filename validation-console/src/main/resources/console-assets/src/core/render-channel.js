/** 视图更新通道。入口注册渲染函数，功能模块只请求刷新，避免循环依赖。 */
let renderer = null;
let dirtyListener = null;
/** 由启动入口注册唯一渲染器和局部编辑状态提示。 */
function installRenderer(renderPage, onDirty) {
  renderer = renderPage;
  dirtyListener = onDirty;
}
/** 请求同步刷新当前页面；注册前不执行任何DOM操作。 */
function render() {
  if (renderer) renderer();
}
/** 输入时只刷新保存/发布提示，不重建输入框，避免丢失焦点。 */
function signalDirty() {
  if (dirtyListener) dirtyListener();
}

export { installRenderer, render, signalDirty };
