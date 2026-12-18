/** 只处理JSON值、精度保护和JSON Pointer，不访问DOM或后端。 */
/** 只支持 JSON 数据的草稿副本。 */
function copy(v) {
  return JSON.parse(JSON.stringify(v));
}

/** 严格保护样例整数精度；精确金额必须使用字符串并选择 DECIMAL。 */
function parseSample(text) {
  const outside = text.replace(/"(?:\\.|[^"\\])*"/g, '""');
  for (const token of outside.match(/-?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?/g) ||
    []) {
    const n = Number(token);
    if (!Number.isSafeInteger(n))
      throw Error(
        "样例中的精确小数或超大整数请使用 JSON 字符串，规则按需选择 DECIMAL 转换",
      );
  }
  return JSON.parse(text);
}

/** 路径按 JSON Pointer 转义，支持含斜杠和波浪线的业务字段。 */
function escapePointer(s) {
  return String(s).replace(/~/g, "~0").replace(/\//g, "~1");
}

function getAt(value, pointer) {
  if (pointer === "") return value;
  if (!pointer.startsWith("/")) return undefined;
  return pointer
    .slice(1)
    .split("/")
    .reduce(
      (v, k) =>
        v == null ? undefined : v[k.replace(/~1/g, "/").replace(/~0/g, "~")],
      value,
    );
}

/** 样例字段列表有界展示，数组提供固定下标；集合内部路径由用户在 CURRENT 作用域选择。 */
function flattenFields(value, p = "", out = [], depth = 0) {
  if (out.length >= 600 || depth > 20) return out;
  out.push({
    path: p,
    type: Array.isArray(value)
      ? "array"
      : value === null
        ? "null"
        : typeof value,
    value,
  });
  if (value && typeof value === "object")
    Object.keys(value)
      .slice(0, Array.isArray(value) ? 5 : 100)
      .forEach((k) =>
        flattenFields(value[k], p + "/" + escapePointer(k), out, depth + 1),
      );
  return out;
}

export { copy, parseSample, escapePointer, getAt, flattenFields };
