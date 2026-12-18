/** 界面名称与编辑步骤说明。可运行算子仍由后端目录提供。 */
/** 三个独立维度的中文名称；可选值仍由服务端实际目录确定。 */
const labels = {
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
};

const steps = [
  "场景与执行方式",
  "样例与采集配置",
  "比对规则编排",
  "试算与发布",
];

const descriptions = [
  "先确定验证目标，再选择平台实际部署的执行能力。",
  "按 args / result / context 提供样例，选择采集路径和关联字段。",
  "选择实际值、期望值及算子；可组合嵌套表达式和集合操作。",
  "生成 SDK 配置和平台规则，检查样例执行结果后发布。",
];

const lifecycleLabels = {
  DRAFT: "草稿",
  ACTIVE: "接收新实例",
  PAUSED: "已暂停",
  OFFLINE: "已下线",
};

export { labels, steps, descriptions, lifecycleLabels };
