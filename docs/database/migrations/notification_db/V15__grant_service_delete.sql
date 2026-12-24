-- 补齐 notification_service 对 notification_db 的 DELETE 权限。
--
-- 背景：AI 会话留存清理（AiChatRetentionTask）与用户清空 AI 对话历史
-- （AiChatHistoryService -> POST /internal/chat/ai-history/clear）需要删除
-- chat_conversations / chat_messages / chat_read_state / chat_event_outbox 中的
-- 过期或本人 AI 会话关联行；此前开发环境只授予 SELECT, INSERT, UPDATE，
-- 导致清空接口在通知侧报 DELETE command denied，进而 ai-service 返回 COMMON_503。
--
-- 幂等：GRANT 可重复执行；不写 CREATE USER / 密码，避免覆盖环境已设置的凭据。
-- 生产环境若使用更细粒度账号，请按实际 host 与最小权限原则授予对应表的 DELETE。
SET NAMES utf8mb4;
USE notification_db;

GRANT DELETE ON notification_db.* TO 'notification_service'@'%';
FLUSH PRIVILEGES;
