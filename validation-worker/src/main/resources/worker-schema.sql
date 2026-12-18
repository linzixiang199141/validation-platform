-- 可选远程执行器：只创建规则与执行结果缓存，不创建消息表或平台调度表。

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
