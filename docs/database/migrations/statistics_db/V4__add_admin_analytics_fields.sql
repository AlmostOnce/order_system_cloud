SET NAMES utf8mb4;

-- 统计库 P2 扩展：销量事件补充支付渠道与明细行金额。
--
-- 设计说明：
-- 1. statistics_sales_events.channel_code 保存订单支付渠道快照，用于渠道分布统计；
--    历史事件与未携带渠道的 V3 事件为空，报表按 UNKNOWN 归类。
-- 2. statistics_sales_event_items.line_amount 保存订单明细行的应付金额快照，用于按销售额排序的菜品排行；
--    历史事件为空，排行接口用 amountComplete 标记当前结果是否全部具备行金额，不把缺失值当 0 参与排序。
-- 3. 历史回填只从 order_db 取事实：channel_code 取 order_db.orders.pay_channel，
--    line_amount 取 order_db.order_items.line_amount；只更新不一致或为空的行，重复执行无额外写入。
-- 4. 不新建表、不修改既有金额口径；净额与退款由 V5 的退款事件表单独计算。
-- 5. 脚本可重复执行：加列前检查 information_schema。

USE statistics_db;

-- 条件加列：事件头支付渠道。
SET @channel_column_exists = (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = 'statistics_db'
      AND TABLE_NAME = 'statistics_sales_events'
      AND COLUMN_NAME = 'channel_code'
);
SET @channel_ddl = IF(
        @channel_column_exists = 0,
        'ALTER TABLE statistics_sales_events ADD COLUMN channel_code VARCHAR(32) NULL COMMENT ''订单首次支付成功时的支付渠道快照，历史事件为空'' AFTER payable_amount',
        'SELECT 1'
    );
PREPARE channel_stmt FROM @channel_ddl;
EXECUTE channel_stmt;
DEALLOCATE PREPARE channel_stmt;

-- 条件加列：明细行应付金额。
SET @line_amount_column_exists = (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = 'statistics_db'
      AND TABLE_NAME = 'statistics_sales_event_items'
      AND COLUMN_NAME = 'line_amount'
);
SET @line_amount_ddl = IF(
        @line_amount_column_exists = 0,
        'ALTER TABLE statistics_sales_event_items ADD COLUMN line_amount DECIMAL(12,2) NULL COMMENT ''订单明细行应付金额快照，历史事件为空'' AFTER quantity',
        'SELECT 1'
    );
PREPARE line_amount_stmt FROM @line_amount_ddl;
EXECUTE line_amount_stmt;
DEALLOCATE PREPARE line_amount_stmt;

-- 历史事件回填渠道：只更新渠道为空或与订单事实不一致的行。
UPDATE statistics_db.statistics_sales_events AS e
    JOIN order_db.orders AS o ON o.order_id = e.order_id
SET e.channel_code = o.pay_channel
WHERE o.pay_channel IS NOT NULL
  AND (e.channel_code IS NULL OR e.channel_code <> o.pay_channel);

-- 历史事件明细回填行金额：只更新金额为空或与订单明细事实不一致的行。
UPDATE statistics_db.statistics_sales_event_items AS i
    JOIN order_db.order_items AS oi
    ON oi.item_id = i.item_id
SET i.line_amount = oi.line_amount
WHERE oi.line_amount IS NOT NULL
  AND (i.line_amount IS NULL OR i.line_amount <> oi.line_amount);
