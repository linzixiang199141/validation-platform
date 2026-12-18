/** 实例结果中文名称；未知状态保留原编码，避免误解释。 */
export const statusLabels: Record<string, string> = {
  WAIT: "等待数据或执行",
  MATCH: "双边一致",
  PASS: "单边校验通过",
  DIFF: "存在差异",
  MISSING: "数据缺失",
  UNCOMPARABLE: "无法判定",
  ERROR: "执行异常",
  OBSERVED: "仅观察",
};
/** 人工结论与实例结果相互独立。 */
export const resolutionLabels: Record<string, string> = {
  OPEN: "待处理",
  EXPECTED: "符合预期",
  FIXED: "已修复",
  IGNORED: "已忽略",
};
/** 规则状态不等于最终实例状态。 */
export const checkLabels: Record<string, string> = {
  PASS: "通过",
  FAIL: "不通过",
  ERROR: "执行异常",
  UNCOMPARABLE: "无法判定",
  SKIP: "未执行",
};
/** 协议中各类校验的中文名称。 */
export const typeLabels: Record<string, string> = {
  PAIR_COMPARE: "双边比对",
  SINGLE_VALIDATE: "单边校验",
  OBSERVE_ONLY: "仅观察",
};
/** 时间显示统一采用浏览器本地时区，并保留秒级精度。 */
export function time(value: number) {
  return value
    ? new Date(value).toLocaleString("zh-CN", { hour12: false })
    : "—";
}
/** JSON 值按原始结构显示；null 和未上报不伪造为相等。 */
export function json(value: unknown) {
  return value === undefined ? "未上报" : JSON.stringify(value, null, 2);
}
/** 输入框使用本地时间，提交时再转换为 epoch。 */
export function localInput(epoch: number) {
  const d = new Date(epoch);
  return new Date(epoch - d.getTimezoneOffset() * 60000)
    .toISOString()
    .slice(0, 16);
}
