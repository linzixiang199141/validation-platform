/** 文案映射只负责展示，可用类型与算子始终读取后端目录。 */
export const labels: Record<string, string> = {
  PAIR_COMPARE: "双边比对",
  SINGLE_VALIDATE: "单边校验",
  OBSERVE_ONLY: "仅观测",
  FIELD_COMPARE: "字段与计算结果比对",
  ASSERTION: "条件断言",
  AGGREGATE_COMPARE: "集合汇总比对",
  COMPLETENESS: "数据侧完整性",
  BUILTIN: "平台内置",
  SCRIPT: "平台 Lua 脚本",
  EXTENSION: "平台 Java 扩展",
  RPC: "外部 RPC",
  REMOTE: "外部兼容执行",
  ROCKETMQ: "外部 ROCKETMQ",
  DRAFT: "草稿",
  ACTIVE: "接收新实例",
  PAUSED: "已暂停",
  OFFLINE: "已下线",
};
export const steps = [
  "场景与执行方式",
  "样例与采集配置",
  "比对规则编排",
  "试算与发布",
];

/** 目录名称与协议编码分开显示；兼容未提供中文名的旧服务及扩展。 */
export function catalogLabel(item: { name: string; displayName?: string }): string {
  const title = item.displayName?.trim();
  return title && title !== item.name
    ? `${title}（${item.name}）`
    : `${item.name}（未提供中文名称）`;
}
