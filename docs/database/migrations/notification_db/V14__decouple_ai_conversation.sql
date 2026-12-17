-- 聊天会话解绑订单 + AI 助手会话支持 + 消息 AI 元数据列。
--
-- 目的：订单聊天会话（chat_conversations.order_id NOT NULL）无法承载 AI 助手会话
-- （没有订单），需要允许 order_id/order_no/window_id 为空，并新增会话类型列区分
-- ORDER 与 AI；AI 元数据列用于记录回答来源的模型与 token 用量。
--
-- 影响面：既有订单会话行的 order_id 仍然有值，唯一键 uk_chat_order 继续保证
-- 一笔订单至多一个会话；MySQL 唯一索引允许多个 NULL，因此新增的 AI 会话不会
-- 与订单会话的 order_id 唯一键冲突。
--
-- 幂等：ALTER 语句不可重复执行，这里沿用 V3 的预处理写法，先判断列与索引是否
-- 已存在再执行，因此本脚本可重复执行。
SET NAMES utf8mb4;
USE notification_db;

-- 订单相关列改为可空：AI 助手会话没有订单、订单号与窗口。
ALTER TABLE chat_conversations
    MODIFY COLUMN order_id BIGINT NULL COMMENT '关联订单编号，AI 助手会话为空',
    MODIFY COLUMN order_no VARCHAR(64) NULL COMMENT '订单号快照，AI 助手会话为空',
    MODIFY COLUMN window_id BIGINT NULL COMMENT '窗口内部编号，AI 助手会话为空',
    MODIFY COLUMN window_name VARCHAR(120) NOT NULL DEFAULT '' COMMENT '店铺名称快照，AI 助手会话为空';

-- 会话类型列：区分订单会话与 AI 助手会话，默认 ORDER 保证既有行语义不变。
SET
@ddl = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='chat_conversations' AND column_name='conversation_type')=0,
 'ALTER TABLE chat_conversations ADD COLUMN conversation_type VARCHAR(16) NOT NULL DEFAULT ''ORDER'' COMMENT ''会话类型：ORDER 订单会话、AI 助手会话'' AFTER conversation_uuid', 'SELECT 1');
PREPARE chat_conversation_type_migration FROM @ddl;
EXECUTE chat_conversation_type_migration;
DEALLOCATE PREPARE chat_conversation_type_migration;

-- 同一用户同一类型只保留一个会话：订单会话沿用订单唯一键，AI 会话按用户唯一。
SET
@ddl = IF((SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='chat_conversations' AND index_name='uk_chat_type_customer')=0,
 'ALTER TABLE chat_conversations ADD UNIQUE KEY uk_chat_type_customer (conversation_type, customer_id)', 'SELECT 1');
PREPARE chat_type_customer_index_migration FROM @ddl;
EXECUTE chat_type_customer_index_migration;
DEALLOCATE PREPARE chat_type_customer_index_migration;

-- 正文列加宽：模型回答通常长于用户消息，2000 字足够覆盖常见回答，超出由服务端截断。
-- 用户消息的 500 字限制在服务层不变，这里只是把列宽放开到能容纳 AI 回答。
ALTER TABLE chat_messages
    MODIFY COLUMN content VARCHAR(2000) NOT NULL COMMENT '纯文本正文';

-- AI 元数据列：非 AI 消息保持 NULL，不回填历史数据。
SET
@ddl = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='chat_messages' AND column_name='ai_scene')=0,
 'ALTER TABLE chat_messages ADD COLUMN ai_scene VARCHAR(32) NULL COMMENT ''AI 场景编码，非 AI 消息为空''', 'SELECT 1');
PREPARE chat_ai_scene_migration FROM @ddl;
EXECUTE chat_ai_scene_migration;
DEALLOCATE PREPARE chat_ai_scene_migration;

SET
@ddl = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='chat_messages' AND column_name='ai_model')=0,
 'ALTER TABLE chat_messages ADD COLUMN ai_model VARCHAR(64) NULL COMMENT ''回答使用的模型名''', 'SELECT 1');
PREPARE chat_ai_model_migration FROM @ddl;
EXECUTE chat_ai_model_migration;
DEALLOCATE PREPARE chat_ai_model_migration;

SET
@ddl = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='chat_messages' AND column_name='ai_input_tokens')=0,
 'ALTER TABLE chat_messages ADD COLUMN ai_input_tokens INT UNSIGNED NULL COMMENT ''入模 token 数''', 'SELECT 1');
PREPARE chat_ai_input_tokens_migration FROM @ddl;
EXECUTE chat_ai_input_tokens_migration;
DEALLOCATE PREPARE chat_ai_input_tokens_migration;

SET
@ddl = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='chat_messages' AND column_name='ai_output_tokens')=0,
 'ALTER TABLE chat_messages ADD COLUMN ai_output_tokens INT UNSIGNED NULL COMMENT ''产出 token 数''', 'SELECT 1');
PREPARE chat_ai_output_tokens_migration FROM @ddl;
EXECUTE chat_ai_output_tokens_migration;
DEALLOCATE PREPARE chat_ai_output_tokens_migration;

SET
@ddl = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='chat_messages' AND column_name='ai_tool_trace')=0,
 'ALTER TABLE chat_messages ADD COLUMN ai_tool_trace VARCHAR(500) NULL COMMENT ''工具调用摘要：工具名与命中条数''', 'SELECT 1');
PREPARE chat_ai_tool_trace_migration FROM @ddl;
EXECUTE chat_ai_tool_trace_migration;
DEALLOCATE PREPARE chat_ai_tool_trace_migration;
