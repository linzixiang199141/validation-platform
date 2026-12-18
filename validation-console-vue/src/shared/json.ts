/** JSON 深复制同时剥离 Vue 代理，提交时固定草稿快照。 */
export function clone<T>(value: T): T {
  return JSON.parse(JSON.stringify(value)) as T;
}
export function format(value: unknown): string {
  return JSON.stringify(value, null, 2) ?? "null";
}
/** 拒绝不安全整数，金额和大整数使用字符串以免悄悄丢失精度。 */
export function parseJson(text: string): unknown {
  return JSON.parse(text, (_key, value: unknown) => {
    if (
      typeof value === "number" &&
      (!Number.isFinite(value) ||
        (Number.isInteger(value) && !Number.isSafeInteger(value)))
    )
      throw Error("大整数请使用字符串，避免精度丢失");
    return value;
  });
}
/** 按 JSON Pointer 读取嵌套字段；只读取自身属性，数组下标也使用路径片段。 */
export function getAt(root: unknown, pointer: string): unknown {
  if (pointer === "") return root;
  if (!pointer.startsWith("/")) return undefined;
  return pointer
    .slice(1)
    .split("/")
    .reduce<unknown>((v, key) => {
      const k = key.replace(/~1/g, "/").replace(/~0/g, "~");
      return v !== null && typeof v === "object" && Object.hasOwn(v, k)
        ? (v as Record<string, unknown>)[k]
        : undefined;
    }, root);
}
/** 有界字段树，避免大样例无限展开；路径编码符合 JSON Pointer。 */
export function fieldPaths(root: unknown): string[] {
  const paths: string[] = [];
  function walk(v: unknown, p: string, depth: number) {
    if (paths.length >= 500 || depth > 16) return;
    paths.push(p);
    if (v && typeof v === "object")
      for (const [k, x] of Object.entries(v)) {
        if (paths.length >= 500) break;
        walk(
          x,
          p + "/" + k.replace(/~/g, "~0").replace(/\//g, "~1"),
          depth + 1,
        );
      }
  }
  walk(root, "", 0);
  return paths;
}
/** 下载仅包含指定数据，不包含当前认证令牌。 */
export function download(name: string, value: unknown) {
  const url = URL.createObjectURL(
    new Blob([format(value)], { type: "application/json" }),
  );
  const a = document.createElement("a");
  a.href = url;
  a.download = name;
  a.click();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}
/** Clipboard 不可用时明确提示使用文本框手动复制。 */
export async function copyText(value: unknown) {
  if (!navigator.clipboard)
    throw Error("当前浏览器不支持自动复制，请选择 JSON 文本手动复制");
  await navigator.clipboard.writeText(format(value));
}
