-- 可选远程执行器：只创建规则与执行结果缓存，不创建消息表或平台调度表。

CREATE TABLE IF NOT EXISTS validation_rule (
  rule_id VARCHAR(64) NOT NULL COMMENT '规则内容摘要主键；由应用、场景、规则模式、实现标识、兼容类型和完整参数生成',
  app_id VARCHAR(128) NOT NULL COMMENT '接入应用标识；用于场景归属、鉴权与未来租户路由，如trade-source',
  scene_id VARCHAR(128) NOT NULL COMMENT '应用内场景标识；不同应用可同名，与app_id共同定位场景',
  rule_mode VARCHAR(128) COMMENT '规则语义：FIELD_COMPARE字段比对、ASSERTION断言、AGGREGATE_COMPARE集合汇总、COMPLETENESS完整性',
  validator_id VARCHAR(128) NOT NULL COMMENT '规则实现标识；内置规则为BUILTIN，平台扩展填写注册名称；不表示业务SDK必须实现校验器',
  rule_type VARCHAR(128) COMMENT '兼容旧式原子规则名称，如EQ、RANGE；新配置使用rule_mode及表达式描述规则',
  expression_json MEDIUMTEXT COMMENT '规则参数JSON；保存字段路径、嵌套算子和集合表达式，顶层文本script移至script_content',
  script_content MEDIUMTEXT COMMENT '规则顶层Lua脚本文本；未使用文本脚本时为空，由平台脚本执行器处理',
  PRIMARY KEY (rule_id),
  KEY idx_rule_scene (app_id, scene_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='已发布规则定义表；一份不可变规则内容；同应用同场景可被多个方案复用，修改表达式产生新摘要。可选远程worker也使用本表保存本地规则定义。';

CREATE TABLE IF NOT EXISTS sdk_execution (
  task_id VARCHAR(64) NOT NULL COMMENT '远程worker接收到的任务主键；取自平台validation_task.task_id，用于重复派发去重',
  digest VARCHAR(64) NOT NULL COMMENT '完整入站任务内容摘要；同task_id不同任务内容拒绝执行',
  case_id VARCHAR(128) COMMENT '对账实例键；由应用、场景、方案、批次、阶段、业务关联键生成，关联validation_case',
  app_id VARCHAR(128) COMMENT '接入应用标识；用于场景归属、鉴权与未来租户路由，如trade-source',
  scene_id VARCHAR(128) COMMENT '应用内场景标识；不同应用可同名，与app_id共同定位场景',
  executor_ref VARCHAR(128) COMMENT '所属方案中的执行器引用；同引用检查项组成一个任务，关联该方案执行器配置',
  principal VARCHAR(128) COMMENT '入站任务约定的报告身份；随报告交回平台校验',
  plan_digest VARCHAR(128) COMMENT '任务固定的完整方案内容摘要；报告必须匹配，避免错用其他方案的结果',
  evidence_digest VARCHAR(128) COMMENT '任务固定的全部数据侧输入摘要；报告必须匹配，避免错用其他输入的结果',
  validation_type VARCHAR(128) COMMENT '验证类型：PAIR_COMPARE双边或多侧比对，SINGLE_VALIDATE单边规则校验，OBSERVE_ONLY仅观测',
  deadline_at BIGINT NOT NULL COMMENT '平台指定的远程任务执行截止时间，Unix毫秒；worker用剩余时间约束规则执行',
  executor_type VARCHAR(128) COMMENT '执行方式：BUILTIN内置、SCRIPT脚本、EXTENSION平台扩展；REMOTE、RPC、ROCKETMQ需对应适配器',
  executor_principal VARCHAR(128) COMMENT '入站任务executor配置中的执行者身份；保留原始配置供重建任务',
  executor_name VARCHAR(128) COMMENT '入站任务executor配置中的executorRef；保留配置原值',
  endpoint VARCHAR(2048) COMMENT '显式启用远程执行时使用的受信地址；平台本地执行通常为空',
  timeout_ms BIGINT NOT NULL COMMENT '执行器超时预算，单位毫秒；任务创建时间加该值形成任务deadline_at',
  has_executor BOOLEAN NOT NULL COMMENT '入站任务是否携带executor对象：1是，0否；用于准确重建可选配置',
  state VARCHAR(16) NOT NULL COMMENT 'worker执行状态：RUNNING已领取执行，DONE已缓存完整报告；区别于平台任务WAIT或TIMEOUT',
  cost_ms BIGINT NOT NULL COMMENT 'worker本次完整规则报告执行耗时，单位毫秒；完成报告时写入',
  lease_until BIGINT NOT NULL COMMENT 'worker执行租约截止时间，Unix毫秒；过期后允许新执行实例接管',
  lease_token VARCHAR(64) COMMENT 'worker本次执行租约凭据；完成时必须匹配，避免旧执行者提交覆盖',
  PRIMARY KEY (task_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='可选远程执行任务表；远程worker收到的一项任务及执行租约；完成后供重复派发复用报告。默认平台内置执行不写。';

CREATE TABLE IF NOT EXISTS sdk_execution_rule (
  task_id VARCHAR(64) NOT NULL COMMENT '所属worker任务ID；与check_id组成主键，关联本地sdk_execution',
  check_id VARCHAR(128) NOT NULL COMMENT '方案内唯一检查项标识；一次任务报告必须覆盖其全部检查项，用于页面和报告定位',
  rule_id VARCHAR(64) NOT NULL COMMENT '不可变规则摘要键；关联validation_rule.rule_id，同内容规则可被多个方案引用',
  executor_ref VARCHAR(128) NOT NULL COMMENT '收到的检查项执行器引用；随任务快照保存',
  required_flag BOOLEAN NOT NULL COMMENT '是否参与实例通过判定：1必需，0仅记录结果；必需规则跳过或不可比较不能算通过',
  execution_order INT NOT NULL COMMENT '检查项声明顺序，从0开始；用于恢复方案或任务中的规则顺序',
  PRIMARY KEY (task_id, check_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='可选远程任务规则表；远程任务中的一条检查项与worker本地validation_rule的关联。普通采集SDK不写。';

CREATE TABLE IF NOT EXISTS sdk_execution_evidence (
  task_id VARCHAR(64) NOT NULL COMMENT '所属worker任务ID；与source_key组成主键，关联本地sdk_execution',
  source_key VARCHAR(128) NOT NULL COMMENT '入站任务results映射的键；保留数据侧映射身份，常与side一致',
  event_id VARCHAR(128) COMMENT '采集端事件编号；同一传输事件重试沿用原值，用于去重，不作为双侧业务关联键',
  app_id VARCHAR(128) COMMENT '接入应用标识；用于场景归属、鉴权与未来租户路由，如trade-source',
  scene_id VARCHAR(128) COMMENT '应用内场景标识；不同应用可同名，与app_id共同定位场景',
  plan_id VARCHAR(128) COMMENT '运行方案标识；同应用同场景下内容不可覆盖，规则调整后使用新的plan_id',
  run_id VARCHAR(128) COMMENT '采集批次或复验轮次；同一业务键重新验证时更换该值，保留旧实例',
  stage VARCHAR(128) COMMENT '采集结果所在阶段；如CALCULATION计算态，与提交态分开归组',
  match_key VARCHAR(512) COMMENT '业务关联键；同一实例各侧必须一致，由共享上下文或采集关联规则生成，非传输事件ID',
  side VARCHAR(128) COMMENT '数据侧角色；如BASELINE老结果、CANDIDATE新结果，单边仅声明所需侧',
  input_json MEDIUMTEXT COMMENT '本次执行输入的固定JSON快照；由采集端提供，平台不会重新查询业务库还原',
  result_json MEDIUMTEXT COMMENT '该侧真正执行得到的结果JSON；如限额限次allowed等字段，不能用重新计算值冒充实际结果',
  context_json MEDIUMTEXT COMMENT '执行当时的校验依据JSON，对应上报协议evidence；如usedTimes、limitTimes，避免事后读库漂移',
  execution_error MEDIUMTEXT COMMENT '采集端上报的业务执行异常信息；为空仅表示未上报异常，不等于规则已通过',
  observed_at BIGINT COMMENT '采集端记录的业务结果观测时间，Unix毫秒；区别于平台received_at',
  PRIMARY KEY (task_id, source_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='可选远程任务证据表；远程任务收到的一个数据侧的固定输入快照；供worker执行和重试复用。普通采集SDK不写。';

CREATE TABLE IF NOT EXISTS sdk_check_result (
  task_id VARCHAR(64) NOT NULL COMMENT '所属worker任务ID；与check_id组成主键，关联本地sdk_execution',
  check_id VARCHAR(128) NOT NULL COMMENT '方案内唯一检查项标识；一次任务报告必须覆盖其全部检查项，用于页面和报告定位',
  status VARCHAR(32) NOT NULL COMMENT '缓存的逐规则状态：PASS、FAIL、SKIP、UNCOMPARABLE或ERROR；供回传平台及重复任务复用',
  reason_code VARCHAR(256) COMMENT '规则判定的机器可读原因编码；用于按失败原因统计和定位',
  message MEDIUMTEXT COMMENT '规则判定说明；供排查展示，不能替代status或reason_code统计',
  expected_json MEDIUMTEXT COMMENT '规则期望值JSON；可来自另一侧映射字段、常量或输入依据计算，保留对象和数组类型',
  actual_json MEDIUMTEXT COMMENT '规则实际取值JSON；按规则从证据取出，并不固定等于某一侧的全部result',
  evidence_json MEDIUMTEXT COMMENT '本条规则产生的补充判定依据JSON；区别于原始采集表context_json',
  result_order INT NOT NULL COMMENT '已接受报告中的检查项存储顺序，从0开始；用于重建报告',
  PRIMARY KEY (task_id, check_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='可选远程校验报告表；远程worker完成的一条检查结果缓存；回传平台后，由平台另写validation_check_result。';
