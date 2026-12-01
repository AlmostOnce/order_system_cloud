-- 管理操作审计流水库。
--
-- 独立成库而不是并入 statistics_db：审计的底线是「写审计的账号不能删审计」，
-- 若复用对 statistics_db 有全权的 statistics_service 账号，业务服务就能删掉自己的
-- 痕迹。独立库配独立受限账号，边界一眼可见，也便于单独设备份与留存策略。
--
-- 本脚本幂等，可重复执行。
--
-- SET NAMES 必须出现在任何建表语句之前。客户端默认连接字符集不是 utf8mb4 时，
-- MySQL 会把本文件里的中文注释按 latin1 解释一次再转存为 utf8mb4，
-- 落库即变成「å®¡è®¡」这类双重编码乱码，且事后只能靠 ALTER 重写注释修复。
SET NAMES utf8mb4;

CREATE DATABASE IF NOT EXISTS audit_db
    DEFAULT CHARACTER SET utf8mb4
    COLLATE utf8mb4_unicode_ci;

USE audit_db;

-- 审计流水表：只追加，不修改，不删除。
--
-- 不建外键：审计行必须在被审计对象删除后仍然存在（账号注销、档口删除、订单归档）。
-- target_id 用 VARCHAR 而非 BIGINT：部分目标是复合键（如 windowId:productId）。
-- actor_role 存快照：角色事后会变，审计要保留「当时是什么角色」。
-- event_id 为幂等键：上报至少一次投递，靠唯一索引去重。
CREATE TABLE IF NOT EXISTS management_audit_log
(
    audit_id      BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '审计流水主键',
    event_id      VARCHAR(64)     NOT NULL COMMENT '事件唯一标识，形如 服务名:UUID，幂等键',
    request_id    VARCHAR(64)     NULL COMMENT '同一次请求的串联标识',
    occurred_at   DATETIME(3)     NOT NULL COMMENT '动作发生时间（服务端时钟）',
    service_name  VARCHAR(32)     NOT NULL COMMENT '产生事件的服务',
    actor_user_id BIGINT UNSIGNED NULL COMMENT '操作者用户 ID；匿名场景为空',
    actor_role    VARCHAR(32)     NOT NULL COMMENT '操作者角色编码，未解析为 ANONYMOUS',
    action        VARCHAR(48)     NOT NULL COMMENT '动作码，如 REFUND_DECIDE',
    target_type   VARCHAR(32)     NOT NULL COMMENT '目标类型，如 REFUND',
    target_id     VARCHAR(64)     NULL COMMENT '目标标识',
    outcome       VARCHAR(16)     NOT NULL COMMENT 'SUCCESS / FAILURE',
    error_code    VARCHAR(64)     NULL COMMENT '失败时的业务错误码',
    before_state  JSON            NULL COMMENT '变更前关键字段（白名单）',
    after_state   JSON            NULL COMMENT '变更后关键字段（白名单）',
    client_ip     VARCHAR(45)     NULL COMMENT '来源 IP，兼容 IPv6',
    user_agent    VARCHAR(256)    NULL COMMENT '客户端标识，截断存储',
    PRIMARY KEY (audit_id),
    UNIQUE KEY uk_audit_event (event_id),
    KEY idx_audit_occurred (occurred_at),
    KEY idx_audit_actor (actor_user_id, occurred_at),
    KEY idx_audit_target (target_type, target_id, occurred_at),
    KEY idx_audit_action (action, occurred_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci
  COMMENT = '管理操作审计流水，只追加不修改';

-- 审计库账号：只授读与追加，不给 UPDATE / DELETE / DDL。
--
-- 账号名刻意叫 audit_writer 而不是 audit_service，名字直接表明它只能写。
-- audit-service 用这个账号连接它唯一的库；它与 statistics_service 账号的
-- 授权互不相交，任一侧都无法越过自己的库。
--
-- 注意 CREATE USER IF NOT EXISTS 的语义：账号已存在时静默跳过，不会更新密码。
-- 因此改了这里的密码，对已存在的账号必须另行执行：
--   ALTER USER 'audit_writer'@'%' IDENTIFIED BY '<新密码>';
-- 否则服务连接会一直报 1045，而脚本看上去「执行成功」。
CREATE USER IF NOT EXISTS 'audit_writer'@'%' IDENTIFIED BY 'audit_writer_dev_2026';
GRANT INSERT, SELECT ON audit_db.* TO 'audit_writer'@'%';
FLUSH PRIVILEGES;
