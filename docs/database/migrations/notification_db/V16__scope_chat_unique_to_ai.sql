-- 修正聊天会话唯一索引作用域：uk_chat_type_customer 改为只对 AI 会话生效。
--
-- 背景：V14 新增唯一索引 uk_chat_type_customer(conversation_type, customer_id)，
-- 注释意图是「AI 会话按用户唯一」，但订单会话的 conversation_type 恒为 'ORDER'，
-- 组合键实际等价于 (ORDER, customer_id) 唯一，导致同一顾客只能存在一个订单会话。
--
-- 触发链路：顾客 20 已有订单 23 的 ORDER 会话（id=1）。对订单 28 点击「联系商家」时，
-- ChatConversationMapper.create 执行
--   INSERT ... ON DUPLICATE KEY UPDATE order_id=order_id
-- 命中 uk_chat_type_customer 冲突后只对订单 23 的旧行做无操作 UPDATE（order_id 保持不变），
-- 不会抛出 DuplicateKeyException；随后 byOrderCurrent(28) 查不到行返回 null，
-- ChatServiceImpl.open 在 event(saved.getConversationUuid()) 处触发空指针，前端显示系统内部异常。
--
-- 方案：
-- 1. 新增生成列 ai_customer_id：仅 AI 会话取值 customer_id，ORDER 会话恒为 NULL；
-- 2. 在 ai_customer_id 上建唯一索引 uk_chat_ai_customer：MySQL 唯一索引允许多个 NULL，
--    因此 ORDER 会话互不冲突（仍由 uk_chat_order(order_id) 保证一单一话），AI 会话按顾客唯一；
-- 3. 先建新索引再删除旧索引 uk_chat_type_customer，避免切换过程中失去 AI 唯一约束。
--
-- 幂等：列、索引的存在性均通过 information_schema 判断后再执行，可重复执行。
SET NAMES utf8mb4;
USE notification_db;

-- 1. 生成列：ORDER 会话返回 NULL，不占用唯一索引；虚拟列不落盘，不影响既有查询映射。
SET
@ddl = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='chat_conversations' AND column_name='ai_customer_id')=0,
 'ALTER TABLE chat_conversations ADD COLUMN ai_customer_id BIGINT GENERATED ALWAYS AS (IF(conversation_type=''AI'', customer_id, NULL)) VIRTUAL COMMENT ''AI 会话去重键：仅 AI 会话取顾客编号，订单会话恒为 NULL''', 'SELECT 1');
PREPARE chat_ai_customer_column FROM @ddl;
EXECUTE chat_ai_customer_column;
DEALLOCATE PREPARE chat_ai_customer_column;

-- 2. 新的唯一索引：只约束非 NULL 的 ai_customer_id（即 AI 会话）。
SET
@ddl = IF((SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='chat_conversations' AND index_name='uk_chat_ai_customer')=0,
 'ALTER TABLE chat_conversations ADD UNIQUE KEY uk_chat_ai_customer (ai_customer_id)', 'SELECT 1');
PREPARE chat_ai_customer_index FROM @ddl;
EXECUTE chat_ai_customer_index;
DEALLOCATE PREPARE chat_ai_customer_index;

-- 3. 删除旧索引，放开「同一顾客只能有一个订单会话」的错误限制。
SET
@ddl = IF((SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name='chat_conversations' AND index_name='uk_chat_type_customer')>0,
 'ALTER TABLE chat_conversations DROP INDEX uk_chat_type_customer', 'SELECT 1');
PREPARE chat_drop_type_customer_index FROM @ddl;
EXECUTE chat_drop_type_customer_index;
DEALLOCATE PREPARE chat_drop_type_customer_index;
