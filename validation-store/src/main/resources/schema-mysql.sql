CREATE TABLE IF NOT EXISTS scene_plan (
  plan_key VARCHAR(64) NOT NULL COMMENT '已发布方案主键；由app_id、scene_id、plan_id的规范化内容摘要生成',
  app_id VARCHAR(128) NOT NULL COMMENT '接入应用标识；用于场景归属、鉴权与未来租户路由，如trade-source',
  scene_id VARCHAR(128) NOT NULL COMMENT '应用内场景标识；不同应用可同名，与app_id共同定位场景',
  plan_id VARCHAR(128) NOT NULL COMMENT '运行方案标识；同应用同场景下内容不可覆盖，规则调整后使用新的plan_id',
  validation_type VARCHAR(32) NOT NULL COMMENT '验证类型：PAIR_COMPARE双边或多侧比对，SINGLE_VALIDATE单边规则校验，OBSERVE_ONLY仅观测',
  evidence_timeout_ms BIGINT NOT NULL COMMENT '等待预期数据侧的时限，单位毫秒；实例截止时间为平台首次建实例时间加该值',
  created_at BIGINT NOT NULL COMMENT '发布时刻，Unix毫秒',
  PRIMARY KEY (plan_key),
  KEY idx_plan_scene (app_id, scene_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='已发布对账方案表；一个已发布、不可原地覆盖的运行方案；定义场景类型及等待数据时限，供对账实例引用。';

CREATE TABLE IF NOT EXISTS scene_plan_source (
  plan_key VARCHAR(64) NOT NULL COMMENT '方案摘要主键；由app_id、scene_id、plan_id生成，关联scene_plan.plan_key',
  side VARCHAR(128) NOT NULL COMMENT '数据侧角色；如BASELINE老结果、CANDIDATE新结果，单边仅声明所需侧',
  principal VARCHAR(128) NOT NULL COMMENT '允许上报该side的认证主体；在接收RESULT时与实际认证身份比较',
  PRIMARY KEY (plan_key, side)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='方案数据侧定义表；方案要求收到的一个数据侧及有权上报的身份；平台据此判定是否齐边并验证来源。';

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

CREATE TABLE IF NOT EXISTS validation_executor (
  plan_key VARCHAR(64) NOT NULL COMMENT '方案摘要主键；由app_id、scene_id、plan_id生成，关联scene_plan.plan_key',
  executor_ref VARCHAR(128) NOT NULL COMMENT '所属方案中的执行器引用；同引用检查项组成一个任务，关联该方案执行器配置',
  principal VARCHAR(128) NOT NULL COMMENT '允许回传该执行器任务报告的身份；平台执行为platform，远程模式使用配置的独立主体',
  endpoint VARCHAR(2048) COMMENT '显式启用远程执行时使用的受信地址；平台本地执行通常为空',
  executor_type VARCHAR(32) NOT NULL COMMENT '执行方式：BUILTIN内置、SCRIPT脚本、EXTENSION平台扩展；REMOTE、RPC、ROCKETMQ需对应适配器',
  timeout_ms BIGINT NOT NULL COMMENT '执行器超时预算，单位毫秒；任务创建时间加该值形成任务deadline_at',
  PRIMARY KEY (plan_key, executor_ref)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='已发布执行器配置表；方案中的一个执行器；平台按其引用对规则分组创建任务，并按执行方式调度。';

CREATE TABLE IF NOT EXISTS scene_plan_rule (
  plan_key VARCHAR(64) NOT NULL COMMENT '方案摘要主键；由app_id、scene_id、plan_id生成，关联scene_plan.plan_key',
  check_id VARCHAR(128) NOT NULL COMMENT '方案内唯一检查项标识；一次任务报告必须覆盖其全部检查项，用于页面和报告定位',
  rule_id VARCHAR(64) NOT NULL COMMENT '不可变规则摘要键；关联validation_rule.rule_id，同内容规则可被多个方案引用',
  executor_ref VARCHAR(128) NOT NULL COMMENT '所属方案中的执行器引用；同引用检查项组成一个任务，关联该方案执行器配置',
  required_flag BOOLEAN NOT NULL COMMENT '是否参与实例通过判定：1必需，0仅记录结果；必需规则跳过或不可比较不能算通过',
  execution_order INT NOT NULL COMMENT '检查项声明顺序，从0开始；用于恢复方案或任务中的规则顺序',
  PRIMARY KEY (plan_key, check_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='方案规则关联表；方案中的一个检查项；关联不可变规则，固定必需性、执行器及检查顺序。';

CREATE TABLE IF NOT EXISTS validation_case (
  case_id VARCHAR(64) NOT NULL COMMENT '实例主键；由app_id、scene_id、plan_id、run_id、stage、match_key的规范化内容摘要生成',
  app_id VARCHAR(128) NOT NULL COMMENT '接入应用标识；用于场景归属、鉴权与未来租户路由，如trade-source',
  scene_id VARCHAR(128) NOT NULL COMMENT '应用内场景标识；不同应用可同名，与app_id共同定位场景',
  plan_key VARCHAR(64) NOT NULL COMMENT '方案摘要主键；由app_id、scene_id、plan_id生成，关联scene_plan.plan_key',
  plan_id VARCHAR(128) NOT NULL COMMENT '运行方案标识；同应用同场景下内容不可覆盖，规则调整后使用新的plan_id',
  run_id VARCHAR(128) NOT NULL COMMENT '采集批次或复验轮次；同一业务键重新验证时更换该值，保留旧实例',
  stage VARCHAR(128) NOT NULL COMMENT '采集结果所在阶段；如CALCULATION计算态，与提交态分开归组',
  match_key VARCHAR(512) NOT NULL COMMENT '业务关联键；同一实例各侧必须一致，由共享上下文或采集关联规则生成，非传输事件ID',
  validation_type VARCHAR(32) NOT NULL COMMENT '验证类型：PAIR_COMPARE双边或多侧比对，SINGLE_VALIDATE单边规则校验，OBSERVE_ONLY仅观测',
  status VARCHAR(32) NOT NULL COMMENT '当前实例状态：WAIT等待、MATCH双边一致、PASS单边通过、DIFF差异、MISSING缺边、UNCOMPARABLE不可判定、ERROR执行错误、OBSERVED仅观测',
  deadline_at BIGINT NOT NULL COMMENT '等待预期数据侧的截止时间，Unix毫秒；按平台首次建立实例时间加evidence_timeout_ms计算',
  event_seq BIGINT NOT NULL COMMENT '实例内认定事件序号；每次追加认定递增，用于生成outcome_id，不是上报事件次数',
  created_at BIGINT NOT NULL COMMENT '实例建立时间，Unix毫秒',
  updated_at BIGINT NOT NULL COMMENT '最近状态写入时间，Unix毫秒',
  archive_key VARCHAR(160) COMMENT '归档段对象键；空值表示在线数据',
  archive_offset BIGINT NOT NULL DEFAULT 0 COMMENT '段内字节偏移',
  archive_length INT NOT NULL DEFAULT 0 COMMENT '归档实例字节数',
  archive_digest VARCHAR(64) COMMENT 'SHA-256字节摘要',
  archived_at BIGINT NOT NULL DEFAULT 0 COMMENT '归档提交时间Unix毫秒；0未归档',
  PRIMARY KEY (case_id),
  KEY idx_case_scene_status (app_id, scene_id, status, created_at),
  KEY idx_case_scene_created (app_id, scene_id, created_at, case_id),
  KEY idx_case_archive (archived_at,status,updated_at,case_id),
  KEY idx_case_overdue (status,deadline_at,case_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='对账实例主表；同应用、场景、方案、批次、阶段、业务关联键的一次对账；保存当前汇总状态和等待截止时间。';

CREATE TABLE IF NOT EXISTS validation_evidence (
  case_id VARCHAR(64) NOT NULL COMMENT '对账实例键；由应用、场景、方案、批次、阶段、业务关联键生成，关联validation_case',
  event_id VARCHAR(128) NOT NULL COMMENT '采集端事件编号；同一传输事件重试沿用原值，用于去重，不作为双侧业务关联键',
  app_id VARCHAR(128) NOT NULL COMMENT '接入应用标识；用于场景归属、鉴权与未来租户路由，如trade-source',
  scene_id VARCHAR(128) NOT NULL COMMENT '应用内场景标识；不同应用可同名，与app_id共同定位场景',
  plan_id VARCHAR(128) NOT NULL COMMENT '运行方案标识；同应用同场景下内容不可覆盖，规则调整后使用新的plan_id',
  run_id VARCHAR(128) NOT NULL COMMENT '采集批次或复验轮次；同一业务键重新验证时更换该值，保留旧实例',
  stage VARCHAR(128) NOT NULL COMMENT '采集结果所在阶段；如CALCULATION计算态，与提交态分开归组',
  match_key VARCHAR(512) NOT NULL COMMENT '业务关联键；同一实例各侧必须一致，由共享上下文或采集关联规则生成，非传输事件ID',
  side VARCHAR(128) NOT NULL COMMENT '数据侧角色；如BASELINE老结果、CANDIDATE新结果，单边仅声明所需侧',
  input_json MEDIUMTEXT COMMENT '本次执行输入的固定JSON快照；由采集端提供，平台不会重新查询业务库还原',
  result_json MEDIUMTEXT COMMENT '该侧真正执行得到的结果JSON；如限额限次allowed等字段，不能用重新计算值冒充实际结果',
  context_json MEDIUMTEXT COMMENT '执行当时的校验依据JSON，对应上报协议evidence；如usedTimes、limitTimes，避免事后读库漂移',
  execution_error MEDIUMTEXT COMMENT '采集端上报的业务执行异常信息；为空仅表示未上报异常，不等于规则已通过',
  observed_at BIGINT NOT NULL COMMENT '采集端记录的业务结果观测时间，Unix毫秒；区别于平台received_at',
  principal VARCHAR(128) NOT NULL COMMENT '平台认证通过的实际上报身份；必须匹配方案中该side的principal，不能由载荷自报冒充',
  received_at BIGINT NOT NULL COMMENT '平台首次接受该记录的时间，Unix毫秒；传输重试不覆盖首次接收时间',
  PRIMARY KEY (case_id, side),
  KEY idx_evidence_scene_time (app_id, scene_id, observed_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='采集结果证据表；一个实例的一侧终态数据；分别保存真实输入、真实结果和同一时刻的校验依据。双边通常两行，单边一行。';

CREATE TABLE IF NOT EXISTS evidence_inbox (
  event_key VARCHAR(64) NOT NULL COMMENT '去重主键；由认证身份principal、app_id、scene_id、event_id生成摘要，OPEN与RESULT应使用不同事件ID',
  digest VARCHAR(64) NOT NULL COMMENT '事件类别和完整上报内容摘要；同event_key不同摘要视为冲突并拒绝',
  case_id VARCHAR(64) NOT NULL COMMENT '对账实例键；由应用、场景、方案、批次、阶段、业务关联键生成，关联validation_case',
  event_id VARCHAR(128) NOT NULL COMMENT '采集端事件编号；同一传输事件重试沿用原值，用于去重，不作为双侧业务关联键',
  principal VARCHAR(128) NOT NULL COMMENT '平台认证后的上报主体；参与事件去重主键生成，不能用业务载荷替代',
  app_id VARCHAR(128) NOT NULL COMMENT '接入应用标识；用于场景归属、鉴权与未来租户路由，如trade-source',
  scene_id VARCHAR(128) NOT NULL COMMENT '应用内场景标识；不同应用可同名，与app_id共同定位场景',
  side VARCHAR(128) COMMENT 'RESULT对应的数据侧；仅登记实例的OPEN事件允许为空，不表示缺边结果已到达',
  event_type VARCHAR(16) NOT NULL COMMENT '上报类型：OPEN只登记待验证实例，RESULT提交一侧真实结果；二者都参与事件去重',
  received_at BIGINT NOT NULL COMMENT '平台首次接受该记录的时间，Unix毫秒；传输重试不覆盖首次接收时间',
  PRIMARY KEY (event_key),
  KEY idx_inbox_case (case_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='上报事件去重表；一条已接受上报事件的身份及内容摘要；防止重投重复处理，并识别同事件编号不同内容的冲突。';

CREATE TABLE IF NOT EXISTS validation_task (
  task_id VARCHAR(64) NOT NULL COMMENT '任务主键；由case_id、完整方案摘要、固定证据摘要、executor_ref生成，同执行器多规则共用一个任务',
  case_id VARCHAR(64) NOT NULL COMMENT '对账实例键；由应用、场景、方案、批次、阶段、业务关联键生成，关联validation_case',
  executor_ref VARCHAR(128) NOT NULL COMMENT '所属方案中的执行器引用；同引用检查项组成一个任务，关联该方案执行器配置',
  principal VARCHAR(128) NOT NULL COMMENT '任务报告允许使用的认证身份；平台本地执行固定platform',
  plan_digest VARCHAR(64) NOT NULL COMMENT '任务固定的完整方案内容摘要；报告必须匹配，避免错用其他方案的结果',
  evidence_digest VARCHAR(64) NOT NULL COMMENT '任务固定的全部数据侧输入摘要；报告必须匹配，避免错用其他输入的结果',
  deadline_at BIGINT NOT NULL COMMENT '任务执行截止时间，Unix毫秒；任务创建时加执行器timeout_ms，与实例等数据截止时间独立',
  status VARCHAR(16) NOT NULL COMMENT '任务状态：WAIT等待报告，DONE完整报告已接受，TIMEOUT到期仍未收到报告',
  report_digest VARCHAR(64) COMMENT '已接受报告中检查结果的摘要；相同报告幂等，已有报告时不同内容拒绝',
  cost_ms BIGINT NOT NULL COMMENT '报告携带的执行耗时，单位毫秒；无报告为0，当前平台内置派发未主动计时，不能直接视为完整耗时指标',
  created_at BIGINT NOT NULL COMMENT '创建时间，Unix毫秒',
  updated_at BIGINT NOT NULL COMMENT '报告或超时更新时间，Unix毫秒',
  PRIMARY KEY (task_id),
  KEY idx_task_case (case_id),
  KEY idx_task_overdue (status,deadline_at,task_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='规则执行任务表；一个实例中同执行器的一组检查任务；固定方案和证据摘要，记录报告是否到达及执行超时。';

CREATE TABLE IF NOT EXISTS validation_check_result (
  task_id VARCHAR(64) NOT NULL COMMENT '所属平台执行任务ID；与check_id组成主键，关联validation_task.task_id',
  case_id VARCHAR(64) NOT NULL COMMENT '对账实例键；由应用、场景、方案、批次、阶段、业务关联键生成，关联validation_case',
  rule_id VARCHAR(64) NOT NULL COMMENT '不可变规则摘要键；关联validation_rule.rule_id，同内容规则可被多个方案引用',
  check_id VARCHAR(128) NOT NULL COMMENT '方案内唯一检查项标识；一次任务报告必须覆盖其全部检查项，用于页面和报告定位',
  status VARCHAR(32) NOT NULL COMMENT '规则状态：PASS满足约束，FAIL存在差异，SKIP不适用，UNCOMPARABLE依据不足，ERROR执行错误',
  reason_code VARCHAR(256) COMMENT '规则判定的机器可读原因编码；用于按失败原因统计和定位',
  message MEDIUMTEXT COMMENT '规则判定说明；供排查展示，不能替代status或reason_code统计',
  expected_json MEDIUMTEXT COMMENT '规则期望值JSON；可来自另一侧映射字段、常量或输入依据计算，保留对象和数组类型',
  actual_json MEDIUMTEXT COMMENT '规则实际取值JSON；按规则从证据取出，并不固定等于某一侧的全部result',
  evidence_json MEDIUMTEXT COMMENT '本条规则产生的补充判定依据JSON；区别于原始采集表context_json',
  result_order INT NOT NULL COMMENT '已接受报告中的检查项存储顺序，从0开始；用于重建报告',
  created_at BIGINT NOT NULL COMMENT '首次接受报告时间，Unix毫秒',
  PRIMARY KEY (task_id, check_id),
  KEY idx_check_case_status (case_id, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='逐规则校验结果表；一个任务中一条检查的终态报告；保存状态、原因、实际值、期望值和补充依据，PASS也落表。';

CREATE TABLE IF NOT EXISTS validation_finding (
  case_id VARCHAR(64) NOT NULL COMMENT '对账实例键；由应用、场景、方案、批次、阶段、业务关联键生成，关联validation_case',
  app_id VARCHAR(128) NOT NULL COMMENT '接入应用标识；用于场景归属、鉴权与未来租户路由，如trade-source',
  scene_id VARCHAR(128) NOT NULL COMMENT '应用内场景标识；不同应用可同名，与app_id共同定位场景',
  status VARCHAR(32) NOT NULL COMMENT '最近一次计算认定状态；异常恢复后也可为WAIT、MATCH或PASS，人工处理不改写此列',
  resolution VARCHAR(16) NOT NULL COMMENT '人工处理状态：OPEN待处理，EXPECTED符合预期，FIXED已复验修复，IGNORED忽略；独立于计算状态',
  owner VARCHAR(128) COMMENT '最近一次人工处理的认证主体；首次自动创建问题时可为空',
  note MEDIUMTEXT COMMENT '最近一次人工处理说明；标记处理状态时必须填写原因',
  verified_case_id VARCHAR(64) COMMENT '用于证明修复的新实例ID；FIXED时要求同应用、场景、业务键、阶段且结果为PASS或MATCH',
  updated_at BIGINT NOT NULL COMMENT '最近状态或处理时间，Unix毫秒',
  PRIMARY KEY (case_id),
  KEY idx_finding_resolution (app_id, scene_id, resolution, updated_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='异常处理主表；一个曾产生异常的实例当前问题状态；计算结果与人工处理状态分列，供定位、处理和复验。';

CREATE TABLE IF NOT EXISTS validation_finding_history (
  case_id VARCHAR(64) NOT NULL COMMENT '对账实例键；由应用、场景、方案、批次、阶段、业务关联键生成，关联validation_case',
  history_order INT NOT NULL COMMENT '同一异常实例内历史顺序，从0开始；与case_id组成主键',
  action VARCHAR(32) NOT NULL COMMENT '历史动作：STATUS自动认定，HANDLE人工处理，REOPEN异常变化后重新打开',
  status VARCHAR(32) NOT NULL COMMENT '写入该条历史时的实例计算状态；与人工处理状态分开记录',
  resolution VARCHAR(16) NOT NULL COMMENT '写入该条历史时的处理状态：OPEN、EXPECTED、FIXED或IGNORED',
  operator VARCHAR(128) COMMENT '该条记录保存的最近处理人；纯自动状态变化可能为空，不一定是本次执行者',
  note MEDIUMTEXT COMMENT '写入该条历史时保存的处理说明；自动状态变化可能沿用已有说明',
  verified_case_id VARCHAR(64) COMMENT '用于证明修复的新实例ID；FIXED时要求同应用、场景、业务键、阶段且结果为PASS或MATCH',
  description MEDIUMTEXT COMMENT '兼容对外历史列表的文字记录；具体筛选优先使用action、status、resolution等独立字段',
  created_at BIGINT NOT NULL COMMENT '该条历史登记时间，Unix毫秒',
  PRIMARY KEY (case_id, history_order)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='异常处理历史表；一次异常状态变化、人工处理或重新打开的记录；保留处理人、原因和复验实例。';

CREATE TABLE IF NOT EXISTS validation_outcome (
  sequence_id BIGINT AUTO_INCREMENT UNIQUE NOT NULL COMMENT '单库自增读取游标；不是事务提交顺序，严格增量不能仅依赖最大ID轮询',
  outcome_id VARCHAR(96) NOT NULL COMMENT '认定事件ID；格式为case_id加冒号加event_seq，关联validation_outcome',
  case_id VARCHAR(64) NOT NULL COMMENT '对账实例键；由应用、场景、方案、批次、阶段、业务关联键生成，关联validation_case',
  app_id VARCHAR(128) NOT NULL COMMENT '接入应用标识；用于场景归属、鉴权与未来租户路由，如trade-source',
  scene_id VARCHAR(128) NOT NULL COMMENT '应用内场景标识；不同应用可同名，与app_id共同定位场景',
  plan_key VARCHAR(64) NOT NULL COMMENT '方案摘要主键；由app_id、scene_id、plan_id生成，关联scene_plan.plan_key',
  plan_id VARCHAR(128) NOT NULL COMMENT '运行方案标识；同应用同场景下内容不可覆盖，规则调整后使用新的plan_id',
  run_id VARCHAR(128) NOT NULL COMMENT '采集批次或复验轮次；同一业务键重新验证时更换该值，保留旧实例',
  stage VARCHAR(128) NOT NULL COMMENT '采集结果所在阶段；如CALCULATION计算态，与提交态分开归组',
  match_key VARCHAR(512) NOT NULL COMMENT '业务关联键；同一实例各侧必须一致，由共享上下文或采集关联规则生成，非传输事件ID',
  validation_type VARCHAR(32) NOT NULL COMMENT '验证类型：PAIR_COMPARE双边或多侧比对，SINGLE_VALIDATE单边规则校验，OBSERVE_ONLY仅观测',
  status VARCHAR(32) NOT NULL COMMENT '本次认定时的实例状态；保留WAIT、MISSING等中间过程，不能直接按流水行数统计唯一实例数',
  deadline_at BIGINT NOT NULL COMMENT '本次认定快照中的实例等待数据截止时间，Unix毫秒；不是事件产生时间或任务截止时间',
  event_seq BIGINT NOT NULL COMMENT '实例内认定事件序号；每次追加认定递增，用于生成outcome_id，不是上报事件次数',
  created_at BIGINT NOT NULL COMMENT '本次认定时间，Unix毫秒',
  PRIMARY KEY (outcome_id),
  KEY idx_outcome_case (case_id, event_seq),
  KEY idx_outcome_scene_status (app_id, scene_id, status, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='对账认定流水表；一个实例某次认定的状态快照头；保留等待、缺边、成功或异常的演进，供历史读取和分析。';

CREATE TABLE IF NOT EXISTS validation_outcome_evidence (
  outcome_id VARCHAR(96) NOT NULL COMMENT '认定事件ID；格式为case_id加冒号加event_seq，关联validation_outcome',
  case_id VARCHAR(64) NOT NULL COMMENT '对账实例键；由应用、场景、方案、批次、阶段、业务关联键生成，关联validation_case',
  side VARCHAR(128) NOT NULL COMMENT '本次认定时已到达的数据侧；与case_id共同引用validation_evidence，未到侧不生成占位行',
  PRIMARY KEY (outcome_id, side)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='认定证据关联表；某次认定时已经收到的一个数据侧引用；读取历史时不会混入后来补到的证据。';

CREATE TABLE IF NOT EXISTS validation_outcome_task (
  outcome_id VARCHAR(96) NOT NULL COMMENT '认定事件ID；格式为case_id加冒号加event_seq，关联validation_outcome',
  task_id VARCHAR(64) NOT NULL COMMENT '本次认定包含的任务ID；与outcome_id组成主键，逻辑引用validation_task',
  case_id VARCHAR(64) NOT NULL COMMENT '对账实例键；由应用、场景、方案、批次、阶段、业务关联键生成，关联validation_case',
  executor_ref VARCHAR(128) NOT NULL COMMENT '所属方案中的执行器引用；同引用检查项组成一个任务，关联该方案执行器配置',
  principal VARCHAR(128) NOT NULL COMMENT '认定时该任务允许回报的身份快照',
  plan_digest VARCHAR(64) NOT NULL COMMENT '任务固定的完整方案内容摘要；报告必须匹配，避免错用其他方案的结果',
  evidence_digest VARCHAR(64) NOT NULL COMMENT '任务固定的全部数据侧输入摘要；报告必须匹配，避免错用其他输入的结果',
  deadline_at BIGINT NOT NULL COMMENT '认定时任务的执行截止时间快照，Unix毫秒',
  status VARCHAR(16) NOT NULL COMMENT '本次认定时任务状态：WAIT、DONE或TIMEOUT；不随当前任务后续更新改变',
  report_digest VARCHAR(64) COMMENT '已接受报告中检查结果的摘要；相同报告幂等，已有报告时不同内容拒绝',
  cost_ms BIGINT NOT NULL COMMENT '认定时报告携带的执行耗时快照，单位毫秒；未报告或未计时为0',
  PRIMARY KEY (outcome_id, task_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='认定任务快照表；某次认定时一个任务的状态与报告摘要快照；历史WAIT不能读到未来才提交的报告。';

CREATE TABLE IF NOT EXISTS durable_work (
  work_id VARCHAR(128) NOT NULL COMMENT '工作幂等键；平台使用case-deadline:实例ID、dispatch:任务ID或task-deadline:任务ID',
  work_bucket INT NOT NULL DEFAULT 0 COMMENT '固定256逻辑桶；CRC32工作ID模256，扩容只重分归属',
  next_claim_at BIGINT NOT NULL DEFAULT 0 COMMENT '下次可竞争时间；待执行为available_at，已领取为lease_until',
  completed_at BIGINT NOT NULL DEFAULT 0 COMMENT '成功完成时间Unix毫秒；0表示未完成，用于分批清理DONE任务',
  queue_name VARCHAR(32) NOT NULL COMMENT '平台队列：DISPATCH规则派发，DEADLINE到期检查，ROCKETMQ_OUTBOUND内部调度消息待发；客户端不写此表',
  case_id VARCHAR(64) COMMENT '平台工作关联的实例ID；用于到期时按主键读取，兼容发送消息工作可为空',
  task_id VARCHAR(64) COMMENT '派发或任务超时关联的任务ID；实例缺边检查工作可为空',
  payload_json MEDIUMTEXT COMMENT '平台ROCKETMQ_OUTBOUND调度事件JSON；普通派发和到期工作只存关联ID；不存客户端采集或报告消息',
  available_at BIGINT NOT NULL COMMENT '允许领取或重试的时间，Unix毫秒；与queue_name、state、lease_until一起筛选到期工作',
  lease_until BIGINT NOT NULL COMMENT '领取租约截止时间，Unix毫秒；0或已过期才允许再次领取',
  lease_token VARCHAR(64) COMMENT '本次领取生成的随机凭据；完成和重试必须匹配，避免过期工作者覆盖新领取者',
  attempts INT NOT NULL COMMENT '本轮成功领取次数；每次领取加1，人工补投后归零，旧次数保存于work_operation审计',
  state VARCHAR(16) NOT NULL COMMENT '工作状态：PENDING待执行或处理中，DONE完成，DEAD终止重试；处理中由租约字段体现',
  last_error VARCHAR(256) COMMENT '最近一次调度或发送失败的异常类型简名；不存业务完整载荷',
  PRIMARY KEY (work_id),
  KEY idx_work_claim (queue_name,state,next_claim_at,work_id),
  KEY idx_work_bucket (queue_name,state,work_bucket,next_claim_at,work_id),
  KEY idx_work_cleanup (queue_name,state,completed_at,work_id),
  KEY idx_work_due (queue_name, state, available_at, lease_until),
  KEY idx_work_browse (queue_name,state,available_at,work_id),
  KEY idx_work_case (case_id,state,work_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='持久调度队列表；一项平台派发、到期检查或内部ROCKETMQ发送工作；保存到期索引、租约和重试状态。';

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

CREATE TABLE IF NOT EXISTS managed_scene (
  scene_key VARCHAR(64) NOT NULL COMMENT '场景管理主键；由app_id和scene_id摘要生成，供列表游标及历史表引用',
  app_id VARCHAR(128) COMMENT '接入应用标识；用于场景归属、鉴权与未来租户路由，如trade-source',
  scene_id VARCHAR(128) COMMENT '应用内场景标识；不同应用可同名，与app_id共同定位场景',
  title VARCHAR(256) COMMENT '场景展示名称',
  owner VARCHAR(128) COMMENT '页面展示的场景负责人；不授予管理权限，与认证操作者actor分开',
  description VARCHAR(2048) COMMENT '场景用途说明',
  status VARCHAR(16) COMMENT '场景状态：DRAFT未发布，ACTIVE接收新实例，PAUSED暂停，OFFLINE下线；已有实例仍允许补齐及报告',
  revision BIGINT NOT NULL COMMENT '并发控制序号；每次管理写操作递增，请求expectedRevision必须与当前值一致',
  draft_key VARCHAR(64) COMMENT '当前编辑设计快照键，关联managed_design；保存新草稿不改变已发布指针',
  published_key VARCHAR(64) COMMENT '当前已发布设计快照键，关联managed_design；从未发布时为空',
  published_plan_id VARCHAR(128) COMMENT '当前已发布的运行plan_id；与app_id、scene_id共同定位scene_plan，区别于草稿plan_id',
  validation_type VARCHAR(32) COMMENT '当前草稿的验证类型，用于列表；运行实例使用其固定scene_plan中的类型',
  point_count INT NOT NULL COMMENT '当前草稿采集点数量',
  sample_rate DOUBLE NOT NULL COMMENT '当前草稿采样比例，0至1；编辑此值不代表已发布或业务SDK已加载',
  created_at BIGINT NOT NULL COMMENT '首次保存时刻，Unix毫秒',
  updated_at BIGINT NOT NULL COMMENT '最后修改时刻，Unix毫秒',
  PRIMARY KEY (scene_key),
  UNIQUE KEY uk_managed_scene (app_id, scene_id),
  KEY idx_managed_app (app_id, status, scene_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='场景管理主表；一个应用的一个接入场景；供页面列表展示，并保存当前草稿、已发布快照指针和启停状态。';

CREATE TABLE IF NOT EXISTS managed_design (
  design_key VARCHAR(64) NOT NULL COMMENT '完整设计与冻结reconcile产物共同生成的摘要主键；相同内容复用，快照保存后不覆盖',
  app_id VARCHAR(128) COMMENT '接入应用标识；用于场景归属、鉴权与未来租户路由，如trade-source',
  scene_id VARCHAR(128) COMMENT '应用内场景标识；不同应用可同名，与app_id共同定位场景',
  plan_id VARCHAR(128) COMMENT '设计中填写的方案标识；草稿可编辑，发布后运行方案按该标识不可覆盖',
  validation_type VARCHAR(32) COMMENT '验证类型：PAIR_COMPARE双边或多侧比对，SINGLE_VALIDATE单边规则校验，OBSERVE_ONLY仅观测',
  evidence_timeout_ms BIGINT NOT NULL COMMENT '等待预期数据侧的时限，单位毫秒；实例截止时间为平台首次建实例时间加该值',
  sources_json MEDIUMTEXT COMMENT '设计原始数据侧到身份的映射JSON；保留编辑内容，发布方案按采集点生成或校验应到侧',
  run_id VARCHAR(128) COMMENT '采集批次或复验轮次；同一业务键重新验证时更换该值，保留旧实例',
  stage VARCHAR(128) COMMENT '采集结果所在阶段；如CALCULATION计算态，与提交态分开归组',
  sample_rate DOUBLE NOT NULL COMMENT '确定性采样比例，范围0至1；0不采集，1全采集，同关联键保持采样一致',
  correlation_mode VARCHAR(32) COMMENT '数据关联方式：CONTEXT复用共享上下文键，RULE按配置字段提取并标准化生成键',
  scope_method VARCHAR(2048) COMMENT '共享上下文作用域方法的完整签名；CONTEXT关联可由该方法切面建立公共关联上下文',
  shared_context_provided BOOLEAN NOT NULL COMMENT '是否确认业务已有共享上下文传递：1是，0否；用于生成采集配置时验证上下文关联条件',
  propagation_json LONGTEXT COMMENT '上下文传递通道配置：通道名、模式、适配器、收发方向、场景白名单及不兼容策略；NULL表示全部关闭',
  delivery_mode VARCHAR(32) COMMENT '投递模式：ASYNC采集线程固定快照后异步发送，SYNC调用线程等待发送结果',
  overflow_policy VARCHAR(32) COMMENT '异步队列满策略：DROP_AND_COUNT丢弃并计数，CALLER_RUNS由调用线程执行并等待',
  worker_threads INT NOT NULL COMMENT 'SDK编排池和传输隔离池各自的线程数，1至64；SYNC仅使用传输池',
  queue_capacity INT NOT NULL COMMENT 'SDK每个投递线程池各自的有界队列容量，1至100000；不与业务线程池共享',
  send_attempts INT NOT NULL COMMENT '单事件最多发送尝试次数，1至10；重试沿用事件ID以保持平台去重',
  send_timeout_ms BIGINT NOT NULL COMMENT 'SDK单事件发送等待总预算，单位毫秒；与平台规则执行超时分开',
  max_snapshot_bytes INT NOT NULL COMMENT 'SDK采集快照序列化字节上限；限制一次采集载荷大小',
  max_snapshot_depth INT NOT NULL COMMENT 'SDK采集快照允许的嵌套深度上限；限制复杂对象遍历',
  shutdown_timeout_ms BIGINT NOT NULL COMMENT 'SDK关闭时等待队列排空的预算，单位毫秒；超过预算后不无限阻塞退出',
  fixtures_json MEDIUMTEXT COMMENT '规则试算的附加脱敏样例和期望检查状态；用于验证规则，不下发业务SDK',
  reconcile_json MEDIUMTEXT COMMENT '发布时冻结的SDK采集配置JSON，草稿为空；不含样例和平台规则正文，下载时复用',
  created_at BIGINT NOT NULL COMMENT '快照首次保存时间，Unix毫秒',
  PRIMARY KEY (design_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='配置设计快照表；一份完整设计及其冻结采集产物的不可变快照；用于重新编辑、历史恢复和下载。相同内容复用快照。';

CREATE TABLE IF NOT EXISTS managed_capture (
  design_key VARCHAR(64) NOT NULL COMMENT '不可变设计快照键；关联managed_design.design_key',
  ordinal INT NOT NULL COMMENT '设计内采集点顺序，从0开始；与design_key组成主键',
  binding_id VARCHAR(128) COMMENT '采集绑定标识；SDK用它定位采集配置，跨场景合并下载时必须避免冲突',
  app_id VARCHAR(128) COMMENT '采集点原始编辑值中的应用ID；生成SDK产物时由场景级配置统一覆盖',
  scene_id VARCHAR(128) COMMENT '采集点原始编辑值中的场景ID；生成SDK产物时由场景级配置统一覆盖',
  plan_id VARCHAR(128) COMMENT '采集点原始编辑值中的方案ID；生成SDK产物时由场景级配置统一覆盖',
  side VARCHAR(128) COMMENT '数据侧角色；如BASELINE老结果、CANDIDATE新结果，单边仅声明所需侧',
  run_id VARCHAR(128) COMMENT '采集点原始编辑值中的批次；生成SDK产物时使用场景级配置',
  stage VARCHAR(128) COMMENT '采集点原始编辑值中的数据阶段；生成SDK产物时使用场景级配置',
  correlation_mode VARCHAR(32) COMMENT '采集点原始关联方式CONTEXT或RULE；生成SDK产物时使用场景级配置',
  key_paths_json MEDIUMTEXT COMMENT '统一关联字段名到JSON Pointer的映射；如orderId映射/args/0/orderId，不同侧可使用不同路径',
  key_transforms_json MEDIUMTEXT COMMENT '各关联字段的标准化规则JSON；在生成统一业务键前执行，使不同侧格式可对齐',
  result_path VARCHAR(2048) COMMENT '真实结果在采集快照中的JSON Pointer，如/result；映射到上报result字段',
  context_path VARCHAR(2048) COMMENT '同一时刻校验依据的JSON Pointer，如/args/0；映射到上报evidence字段',
  observed_at_path VARCHAR(2048) COMMENT '稳定业务观测时间的JSON Pointer；配置时从样例及运行输入提取，供重复采集保持一致',
  sample_rate DOUBLE NOT NULL COMMENT '采集点原始编辑值中的采样比例，0至1；生成SDK产物时使用场景级采样比例',
  principal VARCHAR(128) COMMENT '采集点数据侧的允许上报身份；发布时写入方案sources，运行期校验实际认证身份',
  method_signature VARCHAR(2048) COMMENT 'AOP采集目标方法完整签名；包含类、方法和参数类型，用于准确匹配采集位置',
  timing VARCHAR(32) COMMENT '采集上报时机：RETURN方法返回后，AFTER_COMMIT所属事务提交成功后',
  sample_json MEDIUMTEXT COMMENT '该采集点的脱敏输入样例，含args、result、context；供路径选择和试算，非线上采集数据',
  PRIMARY KEY (design_key, ordinal)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='采集点配置表；一份设计中的一个采集点；保存方法签名、关联键取值、结果路径和脱敏样例。';

CREATE TABLE IF NOT EXISTS managed_rule (
  design_key VARCHAR(64) NOT NULL COMMENT '不可变设计快照键；关联managed_design.design_key',
  ordinal INT NOT NULL COMMENT '设计内规则顺序，从0开始；与design_key组成主键，未完成草稿无需先有唯一check_id',
  check_id VARCHAR(128) COMMENT '方案内唯一检查项标识；一次任务报告必须覆盖其全部检查项，用于页面和报告定位',
  rule_mode VARCHAR(128) COMMENT '规则语义：FIELD_COMPARE字段比对、ASSERTION断言、AGGREGATE_COMPARE集合汇总、COMPLETENESS完整性',
  validator_id VARCHAR(128) COMMENT '规则实现标识；内置规则为BUILTIN，平台扩展填写注册名称；不表示业务SDK必须实现校验器',
  rule_type VARCHAR(128) COMMENT '兼容旧式原子规则名称，如EQ、RANGE；新配置使用rule_mode及表达式描述规则',
  executor_ref VARCHAR(128) COMMENT '设计内执行器引用；发布校验时需能匹配managed_executor中的执行器',
  required_flag BOOLEAN NOT NULL COMMENT '是否参与实例通过判定：1必需，0仅记录结果；必需规则跳过或不可比较不能算通过',
  expression_json MEDIUMTEXT COMMENT '规则参数JSON；保存字段路径、嵌套算子和集合表达式，顶层文本script移至script_content',
  script_content MEDIUMTEXT COMMENT '规则顶层Lua脚本文本；未使用文本脚本时为空，由平台脚本执行器处理',
  PRIMARY KEY (design_key, ordinal)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='设计规则配置表；一份设计中的一条规则；保存页面编辑的表达式、Lua正文、执行器引用和必需性，允许未完成草稿。';

CREATE TABLE IF NOT EXISTS managed_executor (
  design_key VARCHAR(64) NOT NULL COMMENT '不可变设计快照键；关联managed_design.design_key',
  map_key VARCHAR(128) NOT NULL COMMENT '设计executors映射中的键；与design_key组成主键，发布时校验与内部executor_ref一致',
  executor_ref VARCHAR(128) COMMENT '执行器内部引用标识；发布前与设计映射键及规则引用核对',
  principal VARCHAR(128) COMMENT '设计中填写的执行者身份；平台本地执行使用platform',
  endpoint VARCHAR(2048) COMMENT '显式启用远程执行时使用的受信地址；平台本地执行通常为空',
  executor_type VARCHAR(32) COMMENT '执行方式：BUILTIN内置、SCRIPT脚本、EXTENSION平台扩展；REMOTE、RPC、ROCKETMQ需对应适配器',
  timeout_ms BIGINT NOT NULL COMMENT '执行器超时预算，单位毫秒；任务创建时间加该值形成任务deadline_at',
  PRIMARY KEY (design_key, map_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='设计执行器配置表；一份设计中的一个执行器配置；保存页面编辑态的执行方式、身份、地址和超时。';

CREATE TABLE IF NOT EXISTS managed_history (
  scene_key VARCHAR(64) NOT NULL COMMENT '管理场景摘要键；由app_id和scene_id生成，关联managed_scene.scene_key',
  revision BIGINT NOT NULL COMMENT '该次操作完成后的场景并发序号；与scene_key组成主键，可按此选择历史快照',
  operation VARCHAR(32) COMMENT '管理动作：SAVE保存、COPY复制、PUBLISH发布、PAUSE暂停、RESUME恢复、OFFLINE下线、RESTORE恢复历史',
  status VARCHAR(16) COMMENT '该次操作完成后的场景状态：DRAFT、ACTIVE、PAUSED或OFFLINE',
  design_key VARCHAR(64) COMMENT '不可变设计快照键；关联managed_design.design_key',
  actor VARCHAR(128) COMMENT '本次操作通过认证的主体；不采用页面负责人owner作为权限依据',
  note VARCHAR(1024) COMMENT '本次管理操作说明，用于历史展示和追溯',
  created_at BIGINT NOT NULL COMMENT '操作时刻，Unix毫秒',
  PRIMARY KEY (scene_key, revision)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='场景操作历史表；一次场景管理操作；记录操作者、操作后的状态及所对应设计快照，支持追溯和恢复。';

CREATE TABLE IF NOT EXISTS work_operation (
  request_id VARCHAR(64) NOT NULL COMMENT '人工命令幂等ID，重试必须沿用',
  work_id VARCHAR(128) NOT NULL COMMENT '原durable_work工作键',
  operator VARCHAR(128) NOT NULL COMMENT '可信认证主体，当前为租户管理员',
  reason VARCHAR(500) NOT NULL COMMENT '操作原因，不记录敏感原始数据',
  command_digest VARCHAR(64) NOT NULL COMMENT '完整命令摘要，拒绝同ID不同内容',
  before_state VARCHAR(16) NOT NULL COMMENT '操作前状态，目前仅DEAD可补投',
  before_attempts INT NOT NULL COMMENT '上一轮领取次数，补投后开始新轮次',
  last_error VARCHAR(256) COMMENT '操作前最后异常类型',
  created_at BIGINT NOT NULL COMMENT '人工补投时间，Unix毫秒',
  PRIMARY KEY (request_id),
  KEY idx_work_operation_history (work_id,created_at,request_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='平台内部失败任务人工补投审计；与原工作恢复同事务';

CREATE TABLE IF NOT EXISTS notification_subscription (
  subscription_id VARCHAR(64) NOT NULL COMMENT '订阅标识，保存后应用场景不可改变',
  app_id VARCHAR(128) NOT NULL COMMENT '所属应用，控制订阅与投递查询权限',
  scene_id VARCHAR(128) NOT NULL COMMENT '所属对账场景',
  title VARCHAR(128) NOT NULL COMMENT '订阅展示名称',
  channel_ref VARCHAR(64) NOT NULL COMMENT '部署渠道引用，不存URL或凭据',
  target_digest VARCHAR(64) NOT NULL COMMENT '渠道目标指纹，阻止修改部署地址后旧通知转发给新目标',
  event_types VARCHAR(256) NOT NULL COMMENT '逗号分隔事件类型：DIFF、ERROR、UNCOMPARABLE、MISSING、RECOVERED、HANDLED',
  window_ms BIGINT NOT NULL COMMENT '合并时间窗毫秒，1000至3600000',
  enabled BOOLEAN NOT NULL COMMENT '是否为新事件登记通知；关闭不取消已登记投递',
  revision BIGINT NOT NULL COMMENT '乐观锁及冻结分组配置序号',
  updated_by VARCHAR(128) NOT NULL COMMENT '最后修改的认证主体',
  updated_at BIGINT NOT NULL COMMENT '最后修改时间，Unix毫秒',
  PRIMARY KEY (subscription_id),
  KEY idx_notify_subscription_scene (app_id,scene_id,enabled,subscription_id)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='业务通知订阅；按应用场景选择固定部署渠道及事件类型';
CREATE TABLE IF NOT EXISTS notification_delivery (
  delivery_id VARCHAR(64) NOT NULL COMMENT '由订阅序号、事件类型和窗口生成，网络重试保持不变',
  subscription_id VARCHAR(64) NOT NULL COMMENT '来源订阅',
  subscription_revision BIGINT NOT NULL COMMENT '批次创建时订阅序号',
  app_id VARCHAR(128) NOT NULL COMMENT '归属应用',
  scene_id VARCHAR(128) NOT NULL COMMENT '场景',
  channel_ref VARCHAR(64) NOT NULL COMMENT '冻结渠道引用',
  target_digest VARCHAR(64) NOT NULL COMMENT '冻结目标指纹，凭据轮换不影响此值',
  event_type VARCHAR(32) NOT NULL COMMENT '异常、恢复或人工处理事件类型',
  resolution VARCHAR(16) NOT NULL COMMENT '人工处理事件的结论；其它事件为NONE',
  window_end BIGINT NOT NULL COMMENT '合并窗口结束时间，不早于此时发送',
  event_count BIGINT NOT NULL COMMENT '本批次事件数，非去重后的业务实例数',
  first_at BIGINT NOT NULL COMMENT '批次首条事件发生时间',
  last_at BIGINT NOT NULL COMMENT '批次最后事件发生时间',
  sealed BOOLEAN NOT NULL COMMENT '首次发送前封存，防止重试期间内容变化',
  delivered_at BIGINT NULL COMMENT '渠道2xx确认并完成本地登记的时间；不代表已阅读或已修复',
  created_at BIGINT NOT NULL COMMENT '批次创建时间',
  PRIMARY KEY (delivery_id),
  KEY idx_notify_delivery_list (app_id,scene_id,created_at,delivery_id)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='一批合并业务通知；首次发送前封存，之后重试使用相同事件摘要';
CREATE TABLE IF NOT EXISTS notification_event (
  event_id VARCHAR(64) NOT NULL COMMENT '订阅序号加实例及源事件标识的摘要，重复事务幂等',
  delivery_id VARCHAR(64) NOT NULL COMMENT '关联批次',
  case_id VARCHAR(64) NOT NULL COMMENT '关联对账实例，用于详情定位',
  event_seq BIGINT NOT NULL COMMENT '当时的对账结果序号；人工处理另用source_key区分',
  source_key VARCHAR(96) NOT NULL COMMENT 'outcome加结果序号或handling加历史序号',
  status VARCHAR(32) NOT NULL COMMENT '事件发生时计算状态',
  resolution VARCHAR(16) NOT NULL COMMENT '事件发生时人工处理结论，不能据此判定当前已修复',
  occurred_at BIGINT NOT NULL COMMENT '事件发生时刻，Unix毫秒',
  PRIMARY KEY (event_id),
  KEY idx_notify_event_delivery (delivery_id,event_id),
  KEY idx_notify_event_case (case_id,occurred_at,event_id)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='通知批次包含的最小事件索引；不复制业务原始输入与结果';
