-- 已有数据库升级时执行一次；新建数据库已包含此字段。
-- 独立保存上下文通道集合，不修改业务采集结果、历史规则及已冻结配置。
ALTER TABLE managed_design ADD COLUMN propagation_json LONGTEXT NULL
  COMMENT '上下文传递通道配置：通道名、模式、适配器、收发方向、场景白名单及不兼容策略；NULL表示全部关闭'
  AFTER shared_context_provided;
