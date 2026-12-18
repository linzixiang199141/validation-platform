-- 数据生命周期迁移：先备份，在维护窗口逐租户执行；不归档、不删除现有数据。
-- 需先完成work-scheduling-mysql.sql；执行者使用DDL账户，应用账户无需DDL权限。
ALTER TABLE validation_case
  ADD COLUMN archive_key VARCHAR(160) COMMENT '归档段对象键；空值表示在线数据',
  ADD COLUMN archive_offset BIGINT NOT NULL DEFAULT 0 COMMENT '段内字节偏移',
  ADD COLUMN archive_length INT NOT NULL DEFAULT 0 COMMENT '归档实例字节数',
  ADD COLUMN archive_digest VARCHAR(64) COMMENT 'SHA-256字节摘要',
  ADD COLUMN archived_at BIGINT NOT NULL DEFAULT 0 COMMENT '归档提交时间Unix毫秒；0未归档';
CREATE INDEX idx_case_archive ON validation_case (archived_at,status,updated_at,case_id);
CREATE INDEX idx_case_overdue ON validation_case (status,deadline_at,case_id);
CREATE INDEX idx_task_overdue ON validation_task (status,deadline_at,task_id);
CREATE INDEX idx_work_case ON durable_work (case_id,state,work_id);
