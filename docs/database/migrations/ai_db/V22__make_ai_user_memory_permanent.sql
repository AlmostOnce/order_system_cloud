-- P2-6 长期偏好记忆改为统一永久保存：移除固定过期字段与过期索引。
-- 注意：运行时 ai_service 账号仅拥有 SELECT/INSERT/UPDATE/DELETE，没有 DDL 权限。
-- 本脚本必须由具备 ai_db DDL 权限的管理员账号（如 root）执行。
SET NAMES utf8mb4;

USE ai_db;

ALTER TABLE ai_user_memory
    DROP INDEX idx_ai_user_memory_expires,
    DROP COLUMN expires_at,
    COMMENT = 'AI 长期偏好记忆台账：仅存用户显式表达或确认的偏好，统一永久保存，仅用户主动删除/清空或账号注销时清理';
