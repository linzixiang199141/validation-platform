import { searchIndex } from "./search-index.js";

/** 对标题、摘要、分组和标题关键词做多词匹配；优先展示标题命中。 */
export function searchDocuments(query, entries = searchIndex) {
  const tokens = query.trim().toLocaleLowerCase().split(/\s+/).filter(Boolean);
  if (!tokens.length) return [];
  return entries.map((item, order) => {
    const title = item.title.toLocaleLowerCase();
    const text = [item.title, item.summary, item.group, item.terms].join(" ").toLocaleLowerCase();
    return { item, order, score: tokens.every(token => text.includes(token))
      ? tokens.reduce((score, token) => score + (title.includes(token) ? 10 : 1), 0) : 0 };
  }).filter(match => match.score > 0)
    .sort((a, b) => b.score - a.score || a.order - b.order)
    .slice(0, 20).map(match => match.item);
}

/** 仅操作文档 DOM，不读取身份和工作台业务数据。 */
export function initializeDocs(doc = document) {
  const input = doc.getElementById("doc-query");
  const results = doc.getElementById("search-results");
  const status = doc.getElementById("search-status");
  if (input && results && status) {
    const update = () => {
      results.replaceChildren();
      const query = input.value.trim();
      results.hidden = !query;
      if (!query) { status.textContent = ""; return; }
      const matches = searchDocuments(query);
      status.textContent = matches.length ? `找到 ${matches.length} 条相关文档（最多显示 20 条）` : "没有匹配文档，可尝试场景名或组件名。";
      for (const item of matches) {
        const link = doc.createElement("a");
        link.href = item.href;
        const title = doc.createElement("strong");
        title.textContent = item.title;
        const detail = doc.createElement("span");
        detail.textContent = `${item.group} · ${item.summary}`;
        link.append(title, detail);
        results.append(link);
      }
    };
    input.addEventListener("input", update);
    input.addEventListener("keydown", event => {
      if (event.key === "Escape") { input.value = ""; update(); }
    });
  }
  for (const pre of doc.querySelectorAll("pre")) {
    const code = pre.querySelector("code");
    const label = pre.previousElementSibling;
    if (!code || !label?.classList.contains("code-label")) continue;
    const button = doc.createElement("button");
    button.type = "button";
    button.textContent = "复制代码";
    button.setAttribute("aria-label", "复制此代码块");
    const message = doc.createElement("span");
    message.className = "copy-status";
    message.setAttribute("role", "status");
    button.addEventListener("click", async () => {
      try {
        const clipboard = doc.defaultView?.navigator.clipboard;
        if (!clipboard) throw new Error("clipboard unavailable");
        await clipboard.writeText(code.textContent);
        message.textContent = "已复制";
      } catch {
        const range = doc.createRange();
        range.selectNodeContents(code);
        const selection = doc.defaultView?.getSelection();
        selection?.removeAllRanges();
        selection?.addRange(range);
        message.textContent = "已选中，请按 Ctrl/Cmd+C 复制";
      }
    });
    label.append(message, button);
  }
}

if (typeof document !== "undefined") initializeDocs(document);
