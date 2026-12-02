-- 违规前科记录表：处罚升级制的计数来源（违规处置方案 §3.1）。
-- 只对「封禁头像」这一类操作写入（type=AVATAR），管理员手动封禁不进前科；
-- 管理端不提供人工增删入口，有争议走「解封」。
-- 升级规则依赖唯一查询模式「查某人某类 30 天内前科」，索引按 (user_id, type, created_at) 覆盖。
SET NAMES utf8mb4;

USE user_db;

CREATE TABLE user_violation (
    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    user_id     BIGINT       NOT NULL COMMENT '违规用户 ID',
    type        VARCHAR(32)  NOT NULL COMMENT '违规类型，当前仅 AVATAR（违规头像）',
    detail      VARCHAR(255) NOT NULL DEFAULT '' COMMENT '处置摘要（如被封的原文件键）',
    action      VARCHAR(32)  NOT NULL COMMENT '本次执行的处罚：WARN / AUTO_BAN_7D / NONE',
    operator_id BIGINT       NOT NULL COMMENT '触发处置的管理员用户 ID',
    created_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '记录时间，30 天滚动窗口按服务器时间计算',
    PRIMARY KEY (id),
    KEY idx_user_violation_user_type_time (user_id, type, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci
  COMMENT = '违规前科记录：处罚升级制的计数来源';
