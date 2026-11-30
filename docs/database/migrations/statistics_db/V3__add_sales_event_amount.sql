-- 为统计服务补充已支付订单的应付金额事实，使经营报表统一由统计服务输出。
--
-- 设计说明：
-- 1. 只给事件头增加 payable_amount 快照列，不新建日汇总表；报表按 paid_at 区间直接聚合
--    statistics_sales_events 与 statistics_sales_event_items，沿用现有 (paid_at, window_id) 索引。
-- 2. 金额口径为 order_db.orders.payable_amount（订单应付金额），退款不冲减历史销售额。
-- 3. 历史事件由本脚本从订单库回填；新事件由订单服务 V3 契约携带金额，统计服务不再跨库查询。
-- 4. 脚本可重复执行：列已存在时跳过 ALTER，回填只更新与订单事实不一致的行。
SET NAMES utf8mb4;

USE statistics_db;

-- 条件加列：MySQL 不支持 ADD COLUMN IF NOT EXISTS，用 information_schema 判断后动态执行。
SET @amount_column_exists = (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = 'statistics_db'
      AND TABLE_NAME = 'statistics_sales_events'
      AND COLUMN_NAME = 'payable_amount'
);
SET @amount_ddl = IF(
        @amount_column_exists = 0,
        'ALTER TABLE statistics_sales_events ADD COLUMN payable_amount DECIMAL(12,2) NOT NULL DEFAULT 0 COMMENT ''订单应付金额快照，报表销售额口径，退款不冲减'' AFTER event_version',
        'SELECT 1'
    );
PREPARE amount_stmt FROM @amount_ddl;
EXECUTE amount_stmt;
DEALLOCATE PREPARE amount_stmt;

-- 历史回填：只更新金额不一致的事件，重复执行不会产生额外写入。
-- 事件与订单通过 order_id 一一对应；订单服务已保证支付后应付金额不再变化。
UPDATE statistics_sales_events AS e
    JOIN order_db.orders AS o ON o.order_id = e.order_id
SET e.payable_amount = o.payable_amount
WHERE e.payable_amount <> o.payable_amount;
