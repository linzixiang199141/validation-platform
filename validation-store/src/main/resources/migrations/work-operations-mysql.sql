-- 仅在平台数据库执行；多租户逐库迁移。无需访问业务方数据库。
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

-- 只执行一次；已存在时跳过此条，线上先评估建索引影响。
CREATE INDEX idx_work_browse ON durable_work(queue_name,state,available_at,work_id);
