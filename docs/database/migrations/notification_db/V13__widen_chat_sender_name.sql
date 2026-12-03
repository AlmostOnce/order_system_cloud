-- 违规昵称处置（NICKNAME_MODERATION_PLAN §4）：聊天发送人昵称快照 100 -> 128，
-- 容纳 81 字处置名；只扩列宽，历史行不动。
-- 注意：先执行本迁移再发布新代码，顺序不能反。
SET NAMES utf8mb4;
USE notification_db;

ALTER TABLE chat_messages
    MODIFY COLUMN sender_name VARCHAR(128) NOT NULL COMMENT '发送人昵称快照';
