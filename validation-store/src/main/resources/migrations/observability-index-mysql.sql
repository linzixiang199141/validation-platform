-- 现有库可独立执行的索引迁移，不由应用启动自动执行。
-- 执行前使用 SHOW INDEX FROM validation_case 检查同名索引，避免重复执行。
-- 大表上线由 DBA 评估在线 DDL；本次功能开发不直接修改已有本地库。
ALTER TABLE validation_case ADD INDEX idx_case_scene_created (app_id, scene_id, created_at, case_id);
