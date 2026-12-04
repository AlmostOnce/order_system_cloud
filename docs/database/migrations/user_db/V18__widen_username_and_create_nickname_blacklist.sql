-- 违规昵称处置（NICKNAME_MODERATION_PLAN §4）：扩 users.username 容纳 v3 的 81 字处置名、
-- 建昵称黑名单表、修正 user_violation 注释；执行前核对目标库与版本，先备份 users。
-- v4 起新处置名固定为 21 字「违规昵称#16位hex」，扩列保留用于兼容 v3 已生成的长名，不回滚。
-- 注意：先执行本迁移再发布新代码，顺序不能反（旧列宽写 81 字会 Data too long）。
SET NAMES utf8mb4;
USE user_db;

-- 1. 昵称列 64 -> 128：v3 处置名 = 完整原名 + '#' + 16 位 hex，最长 81 字符。
--    整列唯一索引无前缀长度，utf8mb4 下最长 512 字节，低于 InnoDB 767 上限，索引定义不动。
ALTER TABLE users
    MODIFY COLUMN username VARCHAR(128) NOT NULL COMMENT '用户展示昵称，不再作为登录账号';

-- 2. 昵称黑名单词条表：处置自动收录（source=RESET）+ 人工补录（source=MANUAL）。
CREATE TABLE IF NOT EXISTS nickname_blacklist
(
    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    term        VARCHAR(64)  NOT NULL COMMENT '词条原文，按录入时的写法保存',
    normalized  VARCHAR(64)  NOT NULL COMMENT '匹配用：NFKC + 去全部空白/零宽 + 小写',
    source      VARCHAR(16)  NOT NULL DEFAULT 'MANUAL' COMMENT 'MANUAL 人工录入 / RESET 处置自动收录',
    enabled     TINYINT      NOT NULL DEFAULT 1 COMMENT '1 生效 / 0 停用（误收录时用）',
    note        VARCHAR(255) NOT NULL DEFAULT '' COMMENT '备注，如"误判，2026-12-05 停用"',
    operator_id BIGINT       NOT NULL DEFAULT 0 COMMENT '录入人；自动收录时为执行处置的管理员',
    created_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_nickname_blacklist_normalized (normalized),
    KEY idx_nickname_blacklist_enabled (enabled)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci
  COMMENT = '昵称黑名单词条：处置自动收录 + 人工补录';

-- 3. user_violation 复用于昵称前科：注释同步类型与 detail 语义（仅改注释，列定义原样保留）。
ALTER TABLE user_violation
    MODIFY COLUMN type VARCHAR(32) NOT NULL COMMENT '违规类型：AVATAR 违规头像 / NICKNAME 违规昵称，分开计数';
ALTER TABLE user_violation
    MODIFY COLUMN detail VARCHAR(255) NOT NULL DEFAULT '' COMMENT '处置摘要：头像存被封的原文件键，昵称存 旧值=>新值';
