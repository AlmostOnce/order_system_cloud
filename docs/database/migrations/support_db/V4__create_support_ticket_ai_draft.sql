-- S6 工单 AI 回复草稿表：保存模型生成但尚未人工确认的回复草稿与建议分类。
--
-- 设计边界：
--   1. 草稿绝不自动发送给学生。学生收到回复的唯一路径仍是处理人调用既有的 /reply 公开回复接口；
--      处理人确认或修改草稿后由前端填入回复框，人工点击发送才调用 /reply。
--   2. 本表只存一个工单最新一份草稿（ticket_id 唯一），重复生成覆盖草稿正文，已发送后记录 SENT 状态。
--   3. 不存学生原始隐私信息以外的内容；draft_content 由模型基于脱敏问题文本生成，并在服务端限制 1000 字以内。
--
-- 第一条可执行语句固定为 SET NAMES utf8mb4，避免中文注释落库双重编码；执行时需带 --default-character-set=utf8mb4。
SET NAMES utf8mb4;

USE support_db;

CREATE TABLE IF NOT EXISTS support_ticket_ai_draft
(
    id                  BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    ticket_id           BIGINT UNSIGNED NOT NULL COMMENT '工单内部主键，对应 support_ticket.id',
    draft_content       VARCHAR(1000)   NOT NULL COMMENT 'AI 生成的回复草稿正文，人工确认后才可经既有回复接口发出',
    suggested_category  VARCHAR(32)     NOT NULL DEFAULT '' COMMENT '模型建议的分类编码（已按工单类型白名单校验），人工采纳后才更新工单分类',
    status              VARCHAR(16)     NOT NULL DEFAULT 'DRAFT' COMMENT '草稿状态：DRAFT 待人工处理、SENT 已人工公开回复',
    prompt_version      INT UNSIGNED    NULL COMMENT '生成草稿所用的 Prompt 版本号',
    model_name          VARCHAR(128)    NOT NULL DEFAULT '' COMMENT '生成草稿实际生效的模型名称',
    created_by          BIGINT UNSIGNED NOT NULL COMMENT '最近一次生成或覆盖草稿的处理人员工内部用户编号',
    sent_at             DATETIME(3)     NULL COMMENT '对应工单完成人工公开回复的时间',
    created_at          DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '草稿首次生成时间',
    updated_at          DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
        ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '草稿最近更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_support_ticket_ai_draft_ticket (ticket_id),
    KEY idx_support_ticket_ai_draft_status (status)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci
  COMMENT = '工单 AI 回复草稿表：仅存草稿不自动发送，人工确认后走既有公开回复接口';
