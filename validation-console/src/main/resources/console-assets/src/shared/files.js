import { el, toast } from "./dom.js";
import { parseSample } from "./json.js";

/** JSON样例上传与配置下载，不持久化认证令牌。 */
/** 上传 JSON 的内容按数据解析并限制大小，不执行文件。 */
function upload(set) {
  const input = el("input", {
    type: "file",
    accept: ".json,application/json",
    onchange: async (e) => {
      const f = e.target.files[0];
      if (!f) return;
      try {
        if (f.size > 512 * 1024) throw Error("样例文件不能超过 512 KiB");
        set(parseSample(await f.text()));
      } catch (err) {
        toast(err.message);
      }
    },
  });
  return el("label", { class: "file-label" }, "上传 JSON 样例 ", input);
}

/** 下载通过试算的生成物；草稿允许独立下载，不保存令牌。 */
function download(name, value) {
  const url = URL.createObjectURL(
    new Blob([JSON.stringify(value, null, 2)], { type: "application/json" }),
  );
  const a = el("a", { href: url, download: name });
  document.body.append(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

/** 复制JSON到剪贴板失败时仍可从预览框选择文本。 */
async function copyJson(value) {
  try {
    await navigator.clipboard.writeText(JSON.stringify(value, null, 2));
    toast("已复制");
  } catch (e) {
    toast("浏览器不允许访问剪贴板，请从下方预览中选择并复制文本");
  }
}

export { upload, download, copyJson };
