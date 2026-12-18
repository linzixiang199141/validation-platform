CREATE TABLE IF NOT EXISTS managed_scene (
  scene_key VARCHAR(64) NOT NULL COMMENT '应用和场景的摘要主键',
  app_id VARCHAR(128) COMMENT '场景归属应用',
  scene_id VARCHAR(128) COMMENT '场景标识',
  title VARCHAR(256) COMMENT '场景展示名称',
  owner VARCHAR(128) COMMENT '负责人标识，仅展示不作为认证依据',
  description VARCHAR(2048) COMMENT '场景用途说明',
  status VARCHAR(16) COMMENT 'DRAFT、ACTIVE、PAUSED或OFFLINE',
  revision BIGINT NOT NULL COMMENT '每次保存发布或状态修改递增的并发控制序号',
  draft_key VARCHAR(64) COMMENT '当前编辑草稿的不可变快照键',
  published_key VARCHAR(64) COMMENT '当前已发布快照键，未发布时为空',
  published_plan_id VARCHAR(128) COMMENT '当前已发布计划标识',
  validation_type VARCHAR(32) COMMENT '当前草稿的验证类型，用于列表',
  point_count INT NOT NULL COMMENT '当前草稿采集点数量',
  sample_rate DOUBLE NOT NULL COMMENT '当前草稿的采样比例',
  created_at BIGINT NOT NULL COMMENT '首次保存时刻，Unix毫秒',
  updated_at BIGINT NOT NULL COMMENT '最后修改时刻，Unix毫秒',
  PRIMARY KEY (scene_key),
  UNIQUE KEY uk_managed_scene (app_id, scene_id),
  KEY idx_managed_app (app_id, status, scene_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='场景管理当前状态与草稿发布指针';

CREATE TABLE IF NOT EXISTS managed_design (
  design_key VARCHAR(64) NOT NULL COMMENT '完整设计与冻结产物摘要，快照创建后不可修改',
  app_id VARCHAR(128) COMMENT '场景归属应用',
  scene_id VARCHAR(128) COMMENT '场景标识',
  plan_id VARCHAR(128) COMMENT '草稿或发布计划标识',
  validation_type VARCHAR(32) COMMENT '验证输入形态',
  evidence_timeout_ms BIGINT NOT NULL COMMENT '实例等待数据时限，毫秒',
  sources_json MEDIUMTEXT COMMENT '计划原始数据侧到认证身份的映射',
  run_id VARCHAR(128) COMMENT '采集批次',
  stage VARCHAR(128) COMMENT '采集数据阶段',
  sample_rate DOUBLE NOT NULL COMMENT '场景级确定性采样比例',
  correlation_mode VARCHAR(32) COMMENT 'CONTEXT或RULE关联方式',
  scope_method VARCHAR(2048) COMMENT '配置式公共作用域方法签名',
  shared_context_provided BOOLEAN NOT NULL COMMENT '是否确认已有共享上下文传播',
  delivery_mode VARCHAR(32) COMMENT 'SYNC或ASYNC投递模式',
  overflow_policy VARCHAR(32) COMMENT '满队列丢弃或调用线程执行',
  worker_threads INT NOT NULL COMMENT '每个投递线程池的线程数',
  queue_capacity INT NOT NULL COMMENT '每个投递线程池的队列容量',
  send_attempts INT NOT NULL COMMENT '最多发送次数',
  send_timeout_ms BIGINT NOT NULL COMMENT '投递等待预算，毫秒',
  max_snapshot_bytes INT NOT NULL COMMENT '采集快照字节上限',
  max_snapshot_depth INT NOT NULL COMMENT '采集快照嵌套深度上限',
  shutdown_timeout_ms BIGINT NOT NULL COMMENT '关闭排空等待预算，毫秒',
  fixtures_json MEDIUMTEXT COMMENT '附加脱敏测试向量和预期结果，不进入SDK配置',
  reconcile_json MEDIUMTEXT COMMENT '发布时冻结的SDK配置产物，草稿为空，不重新试算生成历史下载内容',
  created_at BIGINT NOT NULL COMMENT '快照首次保存时间，Unix毫秒',
  PRIMARY KEY (design_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='不可变配置快照，固定字段拍平';

CREATE TABLE IF NOT EXISTS managed_capture (
  design_key VARCHAR(64) NOT NULL COMMENT '所属不可变设计快照',
  ordinal INT NOT NULL COMMENT '采集点顺序，从零开始',
  binding_id VARCHAR(128) COMMENT 'SDK采集绑定标识',
  app_id VARCHAR(128) COMMENT '原始绑定中的应用标识',
  scene_id VARCHAR(128) COMMENT '原始绑定中的场景标识',
  plan_id VARCHAR(128) COMMENT '原始绑定中的计划标识',
  side VARCHAR(128) COMMENT '数据侧角色',
  run_id VARCHAR(128) COMMENT '原始绑定批次',
  stage VARCHAR(128) COMMENT '原始绑定阶段',
  correlation_mode VARCHAR(32) COMMENT '原始绑定关联方式',
  key_paths_json MEDIUMTEXT COMMENT '统一关联字段名到JSON Pointer的映射',
  key_transforms_json MEDIUMTEXT COMMENT '关联字段标准化方式映射',
  result_path VARCHAR(2048) COMMENT '结果字段路径',
  context_path VARCHAR(2048) COMMENT '计算依据路径',
  observed_at_path VARCHAR(2048) COMMENT '稳定业务观测时间路径',
  sample_rate DOUBLE NOT NULL COMMENT '原始绑定采样比例',
  principal VARCHAR(128) COMMENT '该侧允许上报的认证身份',
  method_signature VARCHAR(2048) COMMENT '采集方法的完整签名',
  timing VARCHAR(32) COMMENT 'RETURN或AFTER_COMMIT',
  sample_json MEDIUMTEXT COMMENT '该采集点的脱敏args/result/context输入样例',
  PRIMARY KEY (design_key, ordinal)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='不可变设计的采集绑定及样例';

CREATE TABLE IF NOT EXISTS managed_rule (
  design_key VARCHAR(64) NOT NULL COMMENT '所属不可变设计快照',
  ordinal INT NOT NULL COMMENT '规则顺序，未完成草稿也可按顺序保存',
  check_id VARCHAR(128) COMMENT '计划内检查标识',
  rule_mode VARCHAR(128) COMMENT '字段比对或断言等规则模式',
  validator_id VARCHAR(128) COMMENT '规则实现标识',
  rule_type VARCHAR(128) COMMENT '兼容原子算子名称',
  executor_ref VARCHAR(128) COMMENT '所属执行器引用',
  required_flag BOOLEAN NOT NULL COMMENT '是否参与必需规则认定',
  expression_json MEDIUMTEXT COMMENT '嵌套算子和字段路径等动态表达式，不含顶层文本脚本',
  script_content MEDIUMTEXT COMMENT '顶层Lua脚本正文，独立保存',
  PRIMARY KEY (design_key, ordinal)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='不可变设计的规则表达式';

CREATE TABLE IF NOT EXISTS managed_executor (
  design_key VARCHAR(64) NOT NULL COMMENT '所属不可变设计快照',
  map_key VARCHAR(128) NOT NULL COMMENT '执行器字典的键',
  executor_ref VARCHAR(128) COMMENT '执行器内部引用标识',
  principal VARCHAR(128) COMMENT '执行者身份',
  endpoint VARCHAR(2048) COMMENT '可选受信远程地址',
  executor_type VARCHAR(32) COMMENT '执行方式',
  timeout_ms BIGINT NOT NULL COMMENT '规则执行超时毫秒数',
  PRIMARY KEY (design_key, map_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='不可变设计的执行器配置';

CREATE TABLE IF NOT EXISTS managed_history (
  scene_key VARCHAR(64) NOT NULL COMMENT '所属管理场景',
  revision BIGINT NOT NULL COMMENT '该次操作完成后的并发控制序号',
  operation VARCHAR(32) COMMENT 'SAVE、COPY、PUBLISH、PAUSE、RESUME、OFFLINE或RESTORE',
  status VARCHAR(16) COMMENT '操作后的平台状态',
  design_key VARCHAR(64) COMMENT '该次操作对应的设计快照',
  actor VARCHAR(128) COMMENT '认证后的实际操作者',
  note VARCHAR(1024) COMMENT '操作说明',
  created_at BIGINT NOT NULL COMMENT '操作时刻，Unix毫秒',
  PRIMARY KEY (scene_key, revision)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='场景操作历史及对应快照';
