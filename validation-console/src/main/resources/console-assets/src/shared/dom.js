/** 安全DOM构造、提示和基础按钮；用户输入只作为文本。 */
/** 创建 DOM；用户输入一律使用文本或 value，不解释为 HTML。 */
function el(tag, attrs = {}, ...children) {
  const n = document.createElement(tag);
  Object.entries(attrs).forEach(([k, v]) => {
    if (k.startsWith("on")) n.addEventListener(k.slice(2), v);
    else if (k === "class") n.className = v;
    else if (
      k === "checked" ||
      k === "disabled" ||
      k === "hidden" ||
      k === "open"
    )
      n[k] = !!v;
    else if (k === "value") n.value = v;
    else n.setAttribute(k, v);
  });
  children.flat(Infinity).forEach((c) => {
    if (c !== null && c !== undefined)
      n.append(c instanceof Node ? c : document.createTextNode(String(c)));
  });
  return n;
}

/** 可读提示，避免将令牌和请求体写入控制台。 */
function toast(message) {
  const n = document.querySelector("#toast");
  n.textContent = message;
  n.hidden = false;
  clearTimeout(toast.timer);
  toast.timer = setTimeout(() => (n.hidden = true), 6500);
}

function button(label, action, cls = "") {
  return el("button", { class: cls, onclick: action }, label);
}

/** 常规面板与按钮。 */
function panel(title, ...body) {
  return el(
    "section",
    { class: "panel" },
    el("div", { class: "panel-title" }, el("h2", {}, title)),
    ...body,
  );
}

export { el, toast, button, panel };
