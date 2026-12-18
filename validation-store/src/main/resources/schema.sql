CREATE TABLE IF NOT EXISTS scene_plan (
  plan_key VARCHAR(64) NOT NULL,
  app_id VARCHAR(128) NOT NULL,
  scene_id VARCHAR(128) NOT NULL,
  plan_id VARCHAR(128) NOT NULL,
  validation_type VARCHAR(32) NOT NULL,
  evidence_timeout_ms BIGINT NOT NULL,
  created_at BIGINT NOT NULL,
  PRIMARY KEY (plan_key)
);

CREATE INDEX IF NOT EXISTS idx_plan_scene ON scene_plan (app_id, scene_id);

CREATE TABLE IF NOT EXISTS scene_plan_source (
  plan_key VARCHAR(64) NOT NULL,
  side VARCHAR(128) NOT NULL,
  principal VARCHAR(128) NOT NULL,
  PRIMARY KEY (plan_key, side)
);

CREATE TABLE IF NOT EXISTS validation_rule (
  rule_id VARCHAR(64) NOT NULL,
  app_id VARCHAR(128) NOT NULL,
  scene_id VARCHAR(128) NOT NULL,
  rule_mode VARCHAR(128),
  validator_id VARCHAR(128) NOT NULL,
  rule_type VARCHAR(128),
  expression_json TEXT,
  script_content TEXT,
  PRIMARY KEY (rule_id)
);

CREATE INDEX IF NOT EXISTS idx_rule_scene ON validation_rule (app_id, scene_id);

CREATE TABLE IF NOT EXISTS validation_executor (
  plan_key VARCHAR(64) NOT NULL,
  executor_ref VARCHAR(128) NOT NULL,
  principal VARCHAR(128) NOT NULL,
  endpoint VARCHAR(2048),
  executor_type VARCHAR(32) NOT NULL,
  timeout_ms BIGINT NOT NULL,
  PRIMARY KEY (plan_key, executor_ref)
);

CREATE TABLE IF NOT EXISTS scene_plan_rule (
  plan_key VARCHAR(64) NOT NULL,
  check_id VARCHAR(128) NOT NULL,
  rule_id VARCHAR(64) NOT NULL,
  executor_ref VARCHAR(128) NOT NULL,
  required_flag BOOLEAN NOT NULL,
  execution_order INT NOT NULL,
  PRIMARY KEY (plan_key, check_id)
);

CREATE TABLE IF NOT EXISTS validation_case (
  case_id VARCHAR(64) NOT NULL,
  app_id VARCHAR(128) NOT NULL,
  scene_id VARCHAR(128) NOT NULL,
  plan_key VARCHAR(64) NOT NULL,
  plan_id VARCHAR(128) NOT NULL,
  run_id VARCHAR(128) NOT NULL,
  stage VARCHAR(128) NOT NULL,
  match_key VARCHAR(512) NOT NULL,
  validation_type VARCHAR(32) NOT NULL,
  status VARCHAR(32) NOT NULL,
  deadline_at BIGINT NOT NULL,
  event_seq BIGINT NOT NULL,
  created_at BIGINT NOT NULL,
  updated_at BIGINT NOT NULL,
  archive_key VARCHAR(160),
  archive_offset BIGINT NOT NULL DEFAULT 0,
  archive_length INT NOT NULL DEFAULT 0,
  archive_digest VARCHAR(64),
  archived_at BIGINT NOT NULL DEFAULT 0,
  PRIMARY KEY (case_id)
);

CREATE INDEX IF NOT EXISTS idx_case_scene_created ON validation_case (app_id, scene_id, created_at, case_id);

CREATE INDEX IF NOT EXISTS idx_case_scene_status ON validation_case (app_id, scene_id, status, created_at);

CREATE TABLE IF NOT EXISTS validation_evidence (
  case_id VARCHAR(64) NOT NULL,
  event_id VARCHAR(128) NOT NULL,
  app_id VARCHAR(128) NOT NULL,
  scene_id VARCHAR(128) NOT NULL,
  plan_id VARCHAR(128) NOT NULL,
  run_id VARCHAR(128) NOT NULL,
  stage VARCHAR(128) NOT NULL,
  match_key VARCHAR(512) NOT NULL,
  side VARCHAR(128) NOT NULL,
  input_json TEXT,
  result_json TEXT,
  context_json TEXT,
  execution_error TEXT,
  observed_at BIGINT NOT NULL,
  principal VARCHAR(128) NOT NULL,
  received_at BIGINT NOT NULL,
  PRIMARY KEY (case_id, side)
);

CREATE INDEX IF NOT EXISTS idx_evidence_scene_time ON validation_evidence (app_id, scene_id, observed_at);

CREATE TABLE IF NOT EXISTS evidence_inbox (
  event_key VARCHAR(64) NOT NULL,
  digest VARCHAR(64) NOT NULL,
  case_id VARCHAR(64) NOT NULL,
  event_id VARCHAR(128) NOT NULL,
  principal VARCHAR(128) NOT NULL,
  app_id VARCHAR(128) NOT NULL,
  scene_id VARCHAR(128) NOT NULL,
  side VARCHAR(128),
  event_type VARCHAR(16) NOT NULL,
  received_at BIGINT NOT NULL,
  PRIMARY KEY (event_key)
);

CREATE INDEX IF NOT EXISTS idx_inbox_case ON evidence_inbox (case_id);

CREATE TABLE IF NOT EXISTS validation_task (
  task_id VARCHAR(64) NOT NULL,
  case_id VARCHAR(64) NOT NULL,
  executor_ref VARCHAR(128) NOT NULL,
  principal VARCHAR(128) NOT NULL,
  plan_digest VARCHAR(64) NOT NULL,
  evidence_digest VARCHAR(64) NOT NULL,
  deadline_at BIGINT NOT NULL,
  status VARCHAR(16) NOT NULL,
  report_digest VARCHAR(64),
  cost_ms BIGINT NOT NULL,
  created_at BIGINT NOT NULL,
  updated_at BIGINT NOT NULL,
  PRIMARY KEY (task_id)
);

CREATE INDEX IF NOT EXISTS idx_task_case ON validation_task (case_id);

CREATE TABLE IF NOT EXISTS validation_check_result (
  task_id VARCHAR(64) NOT NULL,
  case_id VARCHAR(64) NOT NULL,
  rule_id VARCHAR(64) NOT NULL,
  check_id VARCHAR(128) NOT NULL,
  status VARCHAR(32) NOT NULL,
  reason_code VARCHAR(256),
  message TEXT,
  expected_json TEXT,
  actual_json TEXT,
  evidence_json TEXT,
  result_order INT NOT NULL,
  created_at BIGINT NOT NULL,
  PRIMARY KEY (task_id, check_id)
);

CREATE INDEX IF NOT EXISTS idx_check_case_status ON validation_check_result (case_id, status);

CREATE TABLE IF NOT EXISTS validation_finding (
  case_id VARCHAR(64) NOT NULL,
  app_id VARCHAR(128) NOT NULL,
  scene_id VARCHAR(128) NOT NULL,
  status VARCHAR(32) NOT NULL,
  resolution VARCHAR(16) NOT NULL,
  owner VARCHAR(128),
  note TEXT,
  verified_case_id VARCHAR(64),
  updated_at BIGINT NOT NULL,
  PRIMARY KEY (case_id)
);

CREATE INDEX IF NOT EXISTS idx_finding_resolution ON validation_finding (app_id, scene_id, resolution, updated_at);

CREATE TABLE IF NOT EXISTS validation_finding_history (
  case_id VARCHAR(64) NOT NULL,
  history_order INT NOT NULL,
  action VARCHAR(32) NOT NULL,
  status VARCHAR(32) NOT NULL,
  resolution VARCHAR(16) NOT NULL,
  operator VARCHAR(128),
  note TEXT,
  verified_case_id VARCHAR(64),
  description TEXT,
  created_at BIGINT NOT NULL,
  PRIMARY KEY (case_id, history_order)
);

CREATE TABLE IF NOT EXISTS validation_outcome (
  sequence_id BIGINT GENERATED BY DEFAULT AS IDENTITY UNIQUE NOT NULL,
  outcome_id VARCHAR(96) NOT NULL,
  case_id VARCHAR(64) NOT NULL,
  app_id VARCHAR(128) NOT NULL,
  scene_id VARCHAR(128) NOT NULL,
  plan_key VARCHAR(64) NOT NULL,
  plan_id VARCHAR(128) NOT NULL,
  run_id VARCHAR(128) NOT NULL,
  stage VARCHAR(128) NOT NULL,
  match_key VARCHAR(512) NOT NULL,
  validation_type VARCHAR(32) NOT NULL,
  status VARCHAR(32) NOT NULL,
  deadline_at BIGINT NOT NULL,
  event_seq BIGINT NOT NULL,
  created_at BIGINT NOT NULL,
  PRIMARY KEY (outcome_id)
);

CREATE INDEX IF NOT EXISTS idx_outcome_case ON validation_outcome (case_id, event_seq);

CREATE INDEX IF NOT EXISTS idx_outcome_scene_status ON validation_outcome (app_id, scene_id, status, created_at);

CREATE TABLE IF NOT EXISTS validation_outcome_evidence (
  outcome_id VARCHAR(96) NOT NULL,
  case_id VARCHAR(64) NOT NULL,
  side VARCHAR(128) NOT NULL,
  PRIMARY KEY (outcome_id, side)
);

CREATE TABLE IF NOT EXISTS validation_outcome_task (
  outcome_id VARCHAR(96) NOT NULL,
  task_id VARCHAR(64) NOT NULL,
  case_id VARCHAR(64) NOT NULL,
  executor_ref VARCHAR(128) NOT NULL,
  principal VARCHAR(128) NOT NULL,
  plan_digest VARCHAR(64) NOT NULL,
  evidence_digest VARCHAR(64) NOT NULL,
  deadline_at BIGINT NOT NULL,
  status VARCHAR(16) NOT NULL,
  report_digest VARCHAR(64),
  cost_ms BIGINT NOT NULL,
  PRIMARY KEY (outcome_id, task_id)
);

CREATE TABLE IF NOT EXISTS durable_work (
  work_id VARCHAR(128) NOT NULL,
  work_bucket INT NOT NULL DEFAULT 0,
  next_claim_at BIGINT NOT NULL DEFAULT 0,
  completed_at BIGINT NOT NULL DEFAULT 0,
  queue_name VARCHAR(32) NOT NULL,
  case_id VARCHAR(64),
  task_id VARCHAR(64),
  payload_json TEXT,
  available_at BIGINT NOT NULL,
  lease_until BIGINT NOT NULL,
  lease_token VARCHAR(64),
  attempts INT NOT NULL,
  state VARCHAR(16) NOT NULL,
  last_error VARCHAR(256),
  PRIMARY KEY (work_id)
);

CREATE INDEX IF NOT EXISTS idx_work_claim ON durable_work(queue_name,state,next_claim_at,work_id);
CREATE INDEX IF NOT EXISTS idx_work_bucket ON durable_work(queue_name,state,work_bucket,next_claim_at,work_id);
CREATE INDEX IF NOT EXISTS idx_work_cleanup ON durable_work(queue_name,state,completed_at,work_id);
CREATE INDEX IF NOT EXISTS idx_work_due ON durable_work (queue_name, state, available_at, lease_until);
CREATE INDEX IF NOT EXISTS idx_work_browse ON durable_work(queue_name,state,available_at,work_id);

CREATE TABLE IF NOT EXISTS sdk_execution (
  task_id VARCHAR(64) NOT NULL,
  digest VARCHAR(64) NOT NULL,
  case_id VARCHAR(128),
  app_id VARCHAR(128),
  scene_id VARCHAR(128),
  executor_ref VARCHAR(128),
  principal VARCHAR(128),
  plan_digest VARCHAR(128),
  evidence_digest VARCHAR(128),
  validation_type VARCHAR(128),
  deadline_at BIGINT NOT NULL,
  executor_type VARCHAR(128),
  executor_principal VARCHAR(128),
  executor_name VARCHAR(128),
  endpoint VARCHAR(2048),
  timeout_ms BIGINT NOT NULL,
  has_executor BOOLEAN NOT NULL,
  state VARCHAR(16) NOT NULL,
  cost_ms BIGINT NOT NULL,
  lease_until BIGINT NOT NULL,
  lease_token VARCHAR(64),
  PRIMARY KEY (task_id)
);

CREATE TABLE IF NOT EXISTS sdk_execution_rule (
  task_id VARCHAR(64) NOT NULL,
  check_id VARCHAR(128) NOT NULL,
  rule_id VARCHAR(64) NOT NULL,
  executor_ref VARCHAR(128) NOT NULL,
  required_flag BOOLEAN NOT NULL,
  execution_order INT NOT NULL,
  PRIMARY KEY (task_id, check_id)
);

CREATE TABLE IF NOT EXISTS sdk_execution_evidence (
  task_id VARCHAR(64) NOT NULL,
  source_key VARCHAR(128) NOT NULL,
  event_id VARCHAR(128),
  app_id VARCHAR(128),
  scene_id VARCHAR(128),
  plan_id VARCHAR(128),
  run_id VARCHAR(128),
  stage VARCHAR(128),
  match_key VARCHAR(512),
  side VARCHAR(128),
  input_json TEXT,
  result_json TEXT,
  context_json TEXT,
  execution_error TEXT,
  observed_at BIGINT,
  PRIMARY KEY (task_id, source_key)
);

CREATE TABLE IF NOT EXISTS sdk_check_result (
  task_id VARCHAR(64) NOT NULL,
  check_id VARCHAR(128) NOT NULL,
  status VARCHAR(32) NOT NULL,
  reason_code VARCHAR(256),
  message TEXT,
  expected_json TEXT,
  actual_json TEXT,
  evidence_json TEXT,
  result_order INT NOT NULL,
  PRIMARY KEY (task_id, check_id)
);

CREATE TABLE IF NOT EXISTS managed_scene (
  scene_key VARCHAR(64) NOT NULL,
  app_id VARCHAR(128),
  scene_id VARCHAR(128),
  title VARCHAR(256),
  owner VARCHAR(128),
  description VARCHAR(2048),
  status VARCHAR(16),
  revision BIGINT NOT NULL,
  draft_key VARCHAR(64),
  published_key VARCHAR(64),
  published_plan_id VARCHAR(128),
  validation_type VARCHAR(32),
  point_count INT NOT NULL,
  sample_rate DOUBLE NOT NULL,
  created_at BIGINT NOT NULL,
  updated_at BIGINT NOT NULL,
  PRIMARY KEY (scene_key),
  UNIQUE (app_id, scene_id)
);

CREATE INDEX IF NOT EXISTS idx_managed_app ON managed_scene(app_id,status,scene_key);

CREATE TABLE IF NOT EXISTS managed_design (
  design_key VARCHAR(64) NOT NULL,
  app_id VARCHAR(128),
  scene_id VARCHAR(128),
  plan_id VARCHAR(128),
  validation_type VARCHAR(32),
  evidence_timeout_ms BIGINT NOT NULL,
  sources_json TEXT,
  run_id VARCHAR(128),
  stage VARCHAR(128),
  sample_rate DOUBLE NOT NULL,
  correlation_mode VARCHAR(32),
  scope_method VARCHAR(2048),
  shared_context_provided BOOLEAN NOT NULL,
  propagation_json CLOB,
  delivery_mode VARCHAR(32),
  overflow_policy VARCHAR(32),
  worker_threads INT NOT NULL,
  queue_capacity INT NOT NULL,
  send_attempts INT NOT NULL,
  send_timeout_ms BIGINT NOT NULL,
  max_snapshot_bytes INT NOT NULL,
  max_snapshot_depth INT NOT NULL,
  shutdown_timeout_ms BIGINT NOT NULL,
  fixtures_json TEXT,
  reconcile_json TEXT,
  created_at BIGINT NOT NULL,
  PRIMARY KEY (design_key)
);

CREATE TABLE IF NOT EXISTS managed_capture (
  design_key VARCHAR(64) NOT NULL,
  ordinal INT NOT NULL,
  binding_id VARCHAR(128),
  app_id VARCHAR(128),
  scene_id VARCHAR(128),
  plan_id VARCHAR(128),
  side VARCHAR(128),
  run_id VARCHAR(128),
  stage VARCHAR(128),
  correlation_mode VARCHAR(32),
  key_paths_json TEXT,
  key_transforms_json TEXT,
  result_path VARCHAR(2048),
  context_path VARCHAR(2048),
  observed_at_path VARCHAR(2048),
  sample_rate DOUBLE NOT NULL,
  principal VARCHAR(128),
  method_signature VARCHAR(2048),
  timing VARCHAR(32),
  sample_json TEXT,
  PRIMARY KEY (design_key, ordinal)
);

CREATE TABLE IF NOT EXISTS managed_rule (
  design_key VARCHAR(64) NOT NULL,
  ordinal INT NOT NULL,
  check_id VARCHAR(128),
  rule_mode VARCHAR(128),
  validator_id VARCHAR(128),
  rule_type VARCHAR(128),
  executor_ref VARCHAR(128),
  required_flag BOOLEAN NOT NULL,
  expression_json TEXT,
  script_content TEXT,
  PRIMARY KEY (design_key, ordinal)
);

CREATE TABLE IF NOT EXISTS managed_executor (
  design_key VARCHAR(64) NOT NULL,
  map_key VARCHAR(128) NOT NULL,
  executor_ref VARCHAR(128),
  principal VARCHAR(128),
  endpoint VARCHAR(2048),
  executor_type VARCHAR(32),
  timeout_ms BIGINT NOT NULL,
  PRIMARY KEY (design_key, map_key)
);

CREATE TABLE IF NOT EXISTS managed_history (
  scene_key VARCHAR(64) NOT NULL,
  revision BIGINT NOT NULL,
  operation VARCHAR(32),
  status VARCHAR(16),
  design_key VARCHAR(64),
  actor VARCHAR(128),
  note VARCHAR(1024),
  created_at BIGINT NOT NULL,
  PRIMARY KEY (scene_key, revision)
);

CREATE TABLE IF NOT EXISTS work_operation (
  request_id VARCHAR(64) NOT NULL,
  work_id VARCHAR(128) NOT NULL,
  operator VARCHAR(128) NOT NULL,
  reason VARCHAR(500) NOT NULL,
  command_digest VARCHAR(64) NOT NULL,
  before_state VARCHAR(16) NOT NULL,
  before_attempts INT NOT NULL,
  last_error VARCHAR(256),
  created_at BIGINT NOT NULL,
  PRIMARY KEY (request_id)
);
CREATE INDEX IF NOT EXISTS idx_work_operation_history ON work_operation(work_id,created_at,request_id);

CREATE TABLE IF NOT EXISTS notification_subscription (
  subscription_id VARCHAR(64) NOT NULL,
  app_id VARCHAR(128) NOT NULL,
  scene_id VARCHAR(128) NOT NULL,
  title VARCHAR(128) NOT NULL,
  channel_ref VARCHAR(64) NOT NULL,
  target_digest VARCHAR(64) NOT NULL,
  event_types VARCHAR(256) NOT NULL,
  window_ms BIGINT NOT NULL,
  enabled BOOLEAN NOT NULL,
  revision BIGINT NOT NULL,
  updated_by VARCHAR(128) NOT NULL,
  updated_at BIGINT NOT NULL,
  PRIMARY KEY (subscription_id));
COMMENT ON TABLE notification_subscription IS '业务通知订阅；按应用场景选择固定部署渠道及事件类型';
COMMENT ON COLUMN notification_subscription.subscription_id IS '订阅标识，保存后应用场景不可改变';
COMMENT ON COLUMN notification_subscription.app_id IS '所属应用，控制订阅与投递查询权限';
COMMENT ON COLUMN notification_subscription.scene_id IS '所属对账场景';
COMMENT ON COLUMN notification_subscription.title IS '订阅展示名称';
COMMENT ON COLUMN notification_subscription.channel_ref IS '部署渠道引用，不存URL或凭据';
COMMENT ON COLUMN notification_subscription.target_digest IS '渠道目标指纹，阻止修改部署地址后旧通知转发给新目标';
COMMENT ON COLUMN notification_subscription.event_types IS '逗号分隔事件类型：DIFF、ERROR、UNCOMPARABLE、MISSING、RECOVERED、HANDLED';
COMMENT ON COLUMN notification_subscription.window_ms IS '合并时间窗毫秒，1000至3600000';
COMMENT ON COLUMN notification_subscription.enabled IS '是否为新事件登记通知；关闭不取消已登记投递';
COMMENT ON COLUMN notification_subscription.revision IS '乐观锁及冻结分组配置序号';
COMMENT ON COLUMN notification_subscription.updated_by IS '最后修改的认证主体';
COMMENT ON COLUMN notification_subscription.updated_at IS '最后修改时间，Unix毫秒';
CREATE INDEX IF NOT EXISTS idx_notify_subscription_scene ON notification_subscription (app_id,scene_id,enabled,subscription_id);
CREATE TABLE IF NOT EXISTS notification_delivery (
  delivery_id VARCHAR(64) NOT NULL,
  subscription_id VARCHAR(64) NOT NULL,
  subscription_revision BIGINT NOT NULL,
  app_id VARCHAR(128) NOT NULL,
  scene_id VARCHAR(128) NOT NULL,
  channel_ref VARCHAR(64) NOT NULL,
  target_digest VARCHAR(64) NOT NULL,
  event_type VARCHAR(32) NOT NULL,
  resolution VARCHAR(16) NOT NULL,
  window_end BIGINT NOT NULL,
  event_count BIGINT NOT NULL,
  first_at BIGINT NOT NULL,
  last_at BIGINT NOT NULL,
  sealed BOOLEAN NOT NULL,
  delivered_at BIGINT NULL,
  created_at BIGINT NOT NULL,
  PRIMARY KEY (delivery_id));
COMMENT ON TABLE notification_delivery IS '一批合并业务通知；首次发送前封存，之后重试使用相同事件摘要';
COMMENT ON COLUMN notification_delivery.delivery_id IS '由订阅序号、事件类型和窗口生成，网络重试保持不变';
COMMENT ON COLUMN notification_delivery.subscription_id IS '来源订阅';
COMMENT ON COLUMN notification_delivery.subscription_revision IS '批次创建时订阅序号';
COMMENT ON COLUMN notification_delivery.app_id IS '归属应用';
COMMENT ON COLUMN notification_delivery.scene_id IS '场景';
COMMENT ON COLUMN notification_delivery.channel_ref IS '冻结渠道引用';
COMMENT ON COLUMN notification_delivery.target_digest IS '冻结目标指纹，凭据轮换不影响此值';
COMMENT ON COLUMN notification_delivery.event_type IS '异常、恢复或人工处理事件类型';
COMMENT ON COLUMN notification_delivery.resolution IS '人工处理事件的结论；其它事件为NONE';
COMMENT ON COLUMN notification_delivery.window_end IS '合并窗口结束时间，不早于此时发送';
COMMENT ON COLUMN notification_delivery.event_count IS '本批次事件数，非去重后的业务实例数';
COMMENT ON COLUMN notification_delivery.first_at IS '批次首条事件发生时间';
COMMENT ON COLUMN notification_delivery.last_at IS '批次最后事件发生时间';
COMMENT ON COLUMN notification_delivery.sealed IS '首次发送前封存，防止重试期间内容变化';
COMMENT ON COLUMN notification_delivery.delivered_at IS '渠道2xx确认并完成本地登记的时间；不代表已阅读或已修复';
COMMENT ON COLUMN notification_delivery.created_at IS '批次创建时间';
CREATE INDEX IF NOT EXISTS idx_notify_delivery_list ON notification_delivery (app_id,scene_id,created_at,delivery_id);
CREATE TABLE IF NOT EXISTS notification_event (
  event_id VARCHAR(64) NOT NULL,
  delivery_id VARCHAR(64) NOT NULL,
  case_id VARCHAR(64) NOT NULL,
  event_seq BIGINT NOT NULL,
  source_key VARCHAR(96) NOT NULL,
  status VARCHAR(32) NOT NULL,
  resolution VARCHAR(16) NOT NULL,
  occurred_at BIGINT NOT NULL,
  PRIMARY KEY (event_id));
COMMENT ON TABLE notification_event IS '通知批次包含的最小事件索引；不复制业务原始输入与结果';
COMMENT ON COLUMN notification_event.event_id IS '订阅序号加实例及源事件标识的摘要，重复事务幂等';
COMMENT ON COLUMN notification_event.delivery_id IS '关联批次';
COMMENT ON COLUMN notification_event.case_id IS '关联对账实例，用于详情定位';
COMMENT ON COLUMN notification_event.event_seq IS '当时的对账结果序号；人工处理另用source_key区分';
COMMENT ON COLUMN notification_event.source_key IS 'outcome加结果序号或handling加历史序号';
COMMENT ON COLUMN notification_event.status IS '事件发生时计算状态';
COMMENT ON COLUMN notification_event.resolution IS '事件发生时人工处理结论，不能据此判定当前已修复';
COMMENT ON COLUMN notification_event.occurred_at IS '事件发生时刻，Unix毫秒';
CREATE INDEX IF NOT EXISTS idx_notify_event_delivery ON notification_event (delivery_id,event_id);
CREATE INDEX IF NOT EXISTS idx_notify_event_case ON notification_event (case_id,occurred_at,event_id);

CREATE INDEX IF NOT EXISTS idx_case_archive ON validation_case (archived_at,status,updated_at,case_id);

CREATE INDEX IF NOT EXISTS idx_case_overdue ON validation_case (status,deadline_at,case_id);

CREATE INDEX IF NOT EXISTS idx_task_overdue ON validation_task (status,deadline_at,task_id);

CREATE INDEX IF NOT EXISTS idx_work_case ON durable_work (case_id,state,work_id);
