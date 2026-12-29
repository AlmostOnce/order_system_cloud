-- 学生端周榜支持：为菜品/窗口周期汇总补充 WEEK（ISO 自然周，周一至周日）口径。
-- 仅修改 period_key 长度（CHAR(7) -> VARCHAR(10)）以容纳 YYYY-Www（8字符），并同步更新列/表注释；
-- 既有 ALL、MONTH 行及其主键、索引均不变。回填按已持久化支付事实聚合，不新增业务事实。
-- 幂等说明：MODIFY COLUMN 重复执行目标定义相同；INSERT ... ON DUPLICATE KEY UPDATE 按事实全量覆盖当期汇总，可安全重跑。
-- 第一条可执行语句固定客户端字符集，避免中文注释被二次编码。
SET NAMES utf8mb4;

ALTER TABLE statistics_db.statistics_sales_window_totals
    MODIFY COLUMN period_type VARCHAR(8) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '汇总周期：ALL累计、MONTH自然月、WEEK自然周',
    MODIFY COLUMN period_key VARCHAR(10) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '周期键：ALL累计为ALLTIME，MONTH为YYYY-MM，WEEK为YYYY-Www（ISO自然周）',
    MODIFY COLUMN window_id BIGINT UNSIGNED NOT NULL COMMENT '窗口主键',
    MODIFY COLUMN paid_quantity BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '已支付订单原始购买总份数，不扣退款',
    MODIFY COLUMN updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '汇总最后变更时间',
    COMMENT = '窗口累计、自然月及自然周已支付销量汇总';

ALTER TABLE statistics_db.statistics_sales_product_totals
    MODIFY COLUMN period_type VARCHAR(8) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '汇总周期：ALL累计、MONTH自然月、WEEK自然周',
    MODIFY COLUMN period_key VARCHAR(10) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '周期键：ALL累计为ALLTIME，MONTH为YYYY-MM，WEEK为YYYY-Www（ISO自然周）',
    MODIFY COLUMN window_id BIGINT UNSIGNED NOT NULL COMMENT '下单时所属窗口主键',
    MODIFY COLUMN product_id BIGINT UNSIGNED NOT NULL COMMENT '下单时菜品主键',
    MODIFY COLUMN product_name VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NOT NULL COMMENT '最近一次订单中的菜品名称快照',
    MODIFY COLUMN latest_item_id BIGINT UNSIGNED NOT NULL COMMENT '最近一次名称快照对应的订单明细主键',
    MODIFY COLUMN paid_quantity BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '已支付订单原始购买总份数，不扣退款',
    MODIFY COLUMN updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '汇总最后变更时间',
    COMMENT = '菜品累计、自然月及自然周已支付销量汇总';

-- 从支付事实明细回填历史 WEEK 菜品汇总。
-- YEARWEEK(paid_at, 3) 为 ISO-8601 周模式（周一为周首、首周含当年第一个周四），与 Java IsoFields.WEEK_BASED_YEAR
-- 及 WEEK_OF_WEEK_BASED_YEAR 口径一致；菜名取该周期该菜品最大明细 item_id 对应快照，与在线累加逻辑一致。
INSERT INTO statistics_db.statistics_sales_product_totals
    (period_type, period_key, window_id, product_id, product_name, latest_item_id, paid_quantity)
SELECT 'WEEK', agg.period_key, agg.window_id, agg.product_id, latest.product_name, latest.item_id, agg.paid_quantity
FROM (
    SELECT CONCAT(LEFT(YEARWEEK(e.paid_at, 3), 4), '-W', RIGHT(YEARWEEK(e.paid_at, 3), 2)) AS period_key,
           e.window_id,
           i.product_id,
           MAX(i.item_id) AS max_item_id,
           SUM(i.quantity) AS paid_quantity
    FROM statistics_db.statistics_sales_events e
    INNER JOIN statistics_db.statistics_sales_event_items i ON i.event_id = e.event_id
    GROUP BY period_key, e.window_id, i.product_id
) agg
INNER JOIN statistics_db.statistics_sales_event_items latest ON latest.item_id = agg.max_item_id
ON DUPLICATE KEY UPDATE
    product_name = VALUES(product_name),
    latest_item_id = VALUES(latest_item_id),
    paid_quantity = VALUES(paid_quantity);

-- 窗口 WEEK 汇总直接由已回填的菜品 WEEK 汇总求和，保证窗口合计与菜品明细一致。
INSERT INTO statistics_db.statistics_sales_window_totals
    (period_type, period_key, window_id, paid_quantity)
SELECT 'WEEK', period_key, window_id, SUM(paid_quantity)
FROM statistics_db.statistics_sales_product_totals
WHERE period_type = 'WEEK'
GROUP BY period_key, window_id
ON DUPLICATE KEY UPDATE
    paid_quantity = VALUES(paid_quantity);
