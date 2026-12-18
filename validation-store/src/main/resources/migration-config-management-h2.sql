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
