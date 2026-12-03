-- 举报机制（PENDING_TASKS B6）：独立举报队列，不塞进售后工单。
-- 同一举报人对同一对象只能举报一次；每次有效举报都写一行，累计次数由 COUNT(*) 得出。
SET NAMES utf8mb4;
USE user_db;

CREATE TABLE IF NOT EXISTS content_report
(
    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    reporter_id BIGINT       NOT NULL COMMENT '举报人内部用户 ID',
    target_type VARCHAR(24)  NOT NULL COMMENT '举报对象：COMMENT 评论 / AVATAR 头像 / NICKNAME 昵称',
    target_id   VARCHAR(512) NOT NULL COMMENT '对象公开标识：评论 ID、头像 URL 或昵称文本；永不存内部敏感主键',
    target_content VARCHAR(1000) NOT NULL DEFAULT '' COMMENT '举报时的内容快照：评论正文、头像 URL 或昵称文本；对象被编辑或删除后仍能受理',
    report_type VARCHAR(32)  NOT NULL COMMENT '举报类型：SPAM 垃圾广告 / ABUSE 人身攻击 / OBSCENE 色情低俗 / ADVERTISING 引流广告 / OTHER 其他',
    reason      VARCHAR(500) NOT NULL DEFAULT '' COMMENT '举报人补充说明，可空',
    status      VARCHAR(16)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING 待受理 / PROCESSING 处理中 / RESOLVED 已处置 / REJECTED 已驳回',
    operator_id BIGINT       NULL COMMENT '最后受理/处置的管理员 ID，未处理时为 NULL',
    created_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '举报时间，累计排序的次要键',
    updated_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '状态变更时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_content_report_reporter_target (reporter_id, target_type, target_id),
    KEY idx_content_report_target (target_type, target_id),
    KEY idx_content_report_status_created (status, created_at)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci
  COMMENT = '内容举报队列：每次有效举报一行，按对象聚合得到累计次数';
