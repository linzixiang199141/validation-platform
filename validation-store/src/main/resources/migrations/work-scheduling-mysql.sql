-- 调度迁移：先停止全部旧写入者/Worker，再由DDL账户执行，核对后启动新代码。
-- 包含所有使用durable_work的通知和人工补投写入者，不支持新旧写法混跑。
-- 大表需在维护窗口评估DDL/回填成本。本脚本只提供，不由应用自动执行。
ALTER TABLE durable_work
 ADD COLUMN work_bucket INT NOT NULL DEFAULT 0 COMMENT '固定256逻辑桶，CRC32工作ID模256',
 ADD COLUMN next_claim_at BIGINT NOT NULL DEFAULT 0 COMMENT '待执行时间与领取租约到期时间的较大值',
 ADD COLUMN completed_at BIGINT NOT NULL DEFAULT 0 COMMENT '成功完成Unix毫秒，0表示未知或未完成';
-- 分批回填：维护窗口内不允许并发写入，每批最多10000条并提交。
-- 使用支持DELIMITER的脚本客户端执行；部署账号需临时CREATE ROUTINE权限。
DELIMITER $$
CREATE PROCEDURE migrate_work_schedule_batches()
BEGIN
 DECLARE cursor_id VARCHAR(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin DEFAULT '';
 DECLARE end_id VARCHAR(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin;
 batch_loop: LOOP
  SELECT MAX(work_id) INTO end_id FROM
   (SELECT work_id FROM durable_work WHERE work_id>cursor_id ORDER BY work_id LIMIT 10000) page;
  IF end_id IS NULL THEN LEAVE batch_loop; END IF;
  START TRANSACTION;
  UPDATE durable_work SET work_bucket=MOD(CRC32(work_id),256),
   next_claim_at=GREATEST(available_at,lease_until)
   WHERE work_id>cursor_id AND work_id<=end_id;
  COMMIT;
  SET cursor_id=end_id;
 END LOOP;
END$$
DELIMITER ;
CALL migrate_work_schedule_batches();
DROP PROCEDURE migrate_work_schedule_batches;
-- 历史DONE的完成时间未知，保留0，不自动删除；历史归档由运维确认后另行执行。
CREATE INDEX idx_work_claim ON durable_work(queue_name,state,next_claim_at,work_id);
CREATE INDEX idx_work_bucket ON durable_work(queue_name,state,work_bucket,next_claim_at,work_id);
CREATE INDEX idx_work_cleanup ON durable_work(queue_name,state,completed_at,work_id);
-- 核对：结果应为0，再启动新版全部实例。
SELECT COUNT(*) AS invalid_rows FROM durable_work
 WHERE work_bucket<>MOD(CRC32(work_id),256) OR next_claim_at<>GREATEST(available_at,lease_until);
