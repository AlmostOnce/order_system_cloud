-- AI 展示消息投递表：把「会话已生成」与「用户可见消息已落库」两件事解耦。
--
-- 用途：ai-service 完成模型调用后，把本轮的用户提问与 AI 回答写入本表，由投递任务
-- 异步送到 notification-service 落 chat_messages。这样通知服务不可用时不会拖慢或
-- 中断 AI 回答，消息只是排队等待补投。
--
-- 一条记录对应一次 AI 调用（用户消息与 AI 回答成对），不拆成两条任务：
-- 拆开会让两条任务并发投递，AI 回答可能先于用户提问落库，破坏会话内的消息顺序。
--
-- message_uuid 与 user_message_uuid 由 ai-service 稳定生成，投递重试或重复投递时
-- 保持不变，由通知侧按唯一键去重。
--
-- 幂等：CREATE TABLE IF NOT EXISTS，可重复执行。
SET NAMES utf8mb4;

USE ai_db;

CREATE TABLE IF NOT EXISTS ai_message_outbox
(
    id                BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    event_uuid        CHAR(36)        NOT NULL COMMENT '投递事件UUID，幂等键',
    conversation_id   CHAR(36)        NOT NULL COMMENT '会话UUID，与通知侧 chat_conversations.conversation_uuid 一致',
    user_id           BIGINT          NOT NULL COMMENT '会话归属用户内部编号',
    user_message_uuid CHAR(36)        NOT NULL COMMENT '用户消息UUID，通知侧按此去重',
    message_uuid      CHAR(36)        NOT NULL COMMENT 'AI 回答消息UUID，通知侧按此去重',
    user_message      VARCHAR(1000)   NOT NULL DEFAULT '' COMMENT '用户提问正文，展示用原文',
    assistant_message VARCHAR(2000)   NOT NULL DEFAULT '' COMMENT 'AI 回答正文，展示用原文',
    ai_scene          VARCHAR(32)     NOT NULL DEFAULT '' COMMENT 'AI 场景编码',
    ai_model          VARCHAR(64)     NOT NULL DEFAULT '' COMMENT '回答使用的模型名',
    input_tokens      INT UNSIGNED    NOT NULL DEFAULT 0 COMMENT '入模 token 数',
    output_tokens     INT UNSIGNED    NOT NULL DEFAULT 0 COMMENT '产出 token 数',
    attempts          INT UNSIGNED    NOT NULL DEFAULT 0 COMMENT '已尝试次数',
    next_attempt_at   DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '下次投递时间',
    delivered_at      DATETIME(3)     NULL COMMENT '投递成功时间，为空表示待投递',
    last_error        VARCHAR(500)    NOT NULL DEFAULT '' COMMENT '最近一次失败原因摘要，不含正文',
    created_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at        DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '更新时间',
    PRIMARY KEY (id),
    -- 事件UUID唯一，保证同一事件不会被重复入队。
    UNIQUE KEY uk_ai_message_outbox_event (event_uuid),
    -- 回答消息UUID唯一，重复投递时通知侧据此去重。
    UNIQUE KEY uk_ai_message_outbox_message (message_uuid),
    -- 投递任务按「未投递 + 到期时间 + 顺序」扫描，此索引支撑扫描与顺序投递。
    KEY idx_ai_message_outbox_pending (delivered_at, next_attempt_at, id),
    -- 按用户清理：注销时需要删除该用户未投递的记录（其中同样含正文）。
    KEY idx_ai_message_outbox_user (user_id, delivered_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci
  COMMENT = 'AI 展示消息投递表：会话事件到通知消息的异步投递账本';
