SET NAMES utf8mb4;
SET time_zone = '+08:00';

-- 统计库管理端报表预聚合全量重建脚本（P3）。
--
-- 使用说明：
-- 1. 本脚本从统计事实表重算 statistics_preagg_sales / hourly / product / channel 的
--    DAY 与 MONTH 两个周期，只物化已结束的自然日（< 当前日期），不物化当天未完结数据。
-- 2. 幂等：先清空四张预聚合表再整体重算，重复执行结果一致；整个重建在同一事务内完成，
--    避免并发读取看到半成品。
-- 3. 物化范围写回 statistics_preagg_meta：first_materialized_date 为最早的已结束事实日，
--    last_materialized_date 为昨天（无已结束事实时两者都为空），version 递增使报表缓存失效。
-- 4. 口径与 statistics-service 实时报表、Java 定时物化任务完全一致，详见
--    docs/services/statistics/STATISTICS_CALIBER.md。
-- 5. 本脚本为人工运维脚本，不在服务启动时自动执行；日常增量、历史回填与对账由服务定时任务完成。

USE statistics_db;

START TRANSACTION;

DELETE FROM statistics_preagg_sales;
DELETE FROM statistics_preagg_hourly;
DELETE FROM statistics_preagg_product;
DELETE FROM statistics_preagg_channel;

-- ========== 支付与退款：DAY ==========
INSERT INTO statistics_preagg_sales (period_type, period_key, window_id, order_count, gross_amount)
SELECT 'DAY', DATE_FORMAT(e.paid_at, '%Y-%m-%d'), e.window_id, COUNT(*), COALESCE(SUM(e.payable_amount), 0)
FROM statistics_sales_events AS e
WHERE e.paid_at < CURDATE()
GROUP BY DATE_FORMAT(e.paid_at, '%Y-%m-%d'), e.window_id;

INSERT INTO statistics_preagg_sales (period_type, period_key, window_id, paid_quantity)
SELECT 'DAY', DATE_FORMAT(e.paid_at, '%Y-%m-%d'), e.window_id, COALESCE(SUM(i.quantity), 0)
FROM statistics_sales_events AS e
         JOIN statistics_sales_event_items AS i ON i.event_id = e.event_id
WHERE e.paid_at < CURDATE()
GROUP BY DATE_FORMAT(e.paid_at, '%Y-%m-%d'), e.window_id
ON DUPLICATE KEY UPDATE paid_quantity = VALUES(paid_quantity);

INSERT INTO statistics_preagg_sales (period_type, period_key, window_id, refund_amount, refund_order_count)
SELECT 'DAY', DATE_FORMAT(r.refunded_at, '%Y-%m-%d'), r.window_id, COALESCE(SUM(r.amount), 0), COUNT(DISTINCT r.order_id)
FROM statistics_refund_events AS r
WHERE r.refunded_at < CURDATE()
GROUP BY DATE_FORMAT(r.refunded_at, '%Y-%m-%d'), r.window_id
ON DUPLICATE KEY UPDATE refund_amount = VALUES(refund_amount), refund_order_count = VALUES(refund_order_count);

-- ========== 支付与退款：MONTH ==========
-- 月行只重算已经结束的完整自然月（早于本月 1 日零点），与 Java 定时物化保持一致；
-- 当月未完结数据只存在于 DAY 行，避免月行出现不完整聚合。
INSERT INTO statistics_preagg_sales (period_type, period_key, window_id, order_count, gross_amount)
SELECT 'MONTH', DATE_FORMAT(e.paid_at, '%Y-%m'), e.window_id, COUNT(*), COALESCE(SUM(e.payable_amount), 0)
FROM statistics_sales_events AS e
WHERE e.paid_at < DATE_FORMAT(CURDATE(), '%Y-%m-01')
GROUP BY DATE_FORMAT(e.paid_at, '%Y-%m'), e.window_id;

INSERT INTO statistics_preagg_sales (period_type, period_key, window_id, paid_quantity)
SELECT 'MONTH', DATE_FORMAT(e.paid_at, '%Y-%m'), e.window_id, COALESCE(SUM(i.quantity), 0)
FROM statistics_sales_events AS e
         JOIN statistics_sales_event_items AS i ON i.event_id = e.event_id
WHERE e.paid_at < DATE_FORMAT(CURDATE(), '%Y-%m-01')
GROUP BY DATE_FORMAT(e.paid_at, '%Y-%m'), e.window_id
ON DUPLICATE KEY UPDATE paid_quantity = VALUES(paid_quantity);

INSERT INTO statistics_preagg_sales (period_type, period_key, window_id, refund_amount, refund_order_count)
SELECT 'MONTH', DATE_FORMAT(r.refunded_at, '%Y-%m'), r.window_id, COALESCE(SUM(r.amount), 0), COUNT(DISTINCT r.order_id)
FROM statistics_refund_events AS r
WHERE r.refunded_at < DATE_FORMAT(CURDATE(), '%Y-%m-01')
GROUP BY DATE_FORMAT(r.refunded_at, '%Y-%m'), r.window_id
ON DUPLICATE KEY UPDATE refund_amount = VALUES(refund_amount), refund_order_count = VALUES(refund_order_count);

-- ========== 时段分布：DAY ==========
INSERT INTO statistics_preagg_hourly (period_type, period_key, window_id, stat_hour, order_count, gross_amount)
SELECT 'DAY', DATE_FORMAT(e.paid_at, '%Y-%m-%d'), e.window_id, HOUR(e.paid_at), COUNT(*),
       COALESCE(SUM(e.payable_amount), 0)
FROM statistics_sales_events AS e
WHERE e.paid_at < CURDATE()
GROUP BY DATE_FORMAT(e.paid_at, '%Y-%m-%d'), e.window_id, HOUR(e.paid_at);

INSERT INTO statistics_preagg_hourly (period_type, period_key, window_id, stat_hour, paid_quantity)
SELECT 'DAY', DATE_FORMAT(e.paid_at, '%Y-%m-%d'), e.window_id, HOUR(e.paid_at), COALESCE(SUM(i.quantity), 0)
FROM statistics_sales_events AS e
         JOIN statistics_sales_event_items AS i ON i.event_id = e.event_id
WHERE e.paid_at < CURDATE()
GROUP BY DATE_FORMAT(e.paid_at, '%Y-%m-%d'), e.window_id, HOUR(e.paid_at)
ON DUPLICATE KEY UPDATE paid_quantity = VALUES(paid_quantity);

-- ========== 时段分布：MONTH ==========
INSERT INTO statistics_preagg_hourly (period_type, period_key, window_id, stat_hour, order_count, gross_amount)
SELECT 'MONTH', DATE_FORMAT(e.paid_at, '%Y-%m'), e.window_id, HOUR(e.paid_at), COUNT(*),
       COALESCE(SUM(e.payable_amount), 0)
FROM statistics_sales_events AS e
WHERE e.paid_at < DATE_FORMAT(CURDATE(), '%Y-%m-01')
GROUP BY DATE_FORMAT(e.paid_at, '%Y-%m'), e.window_id, HOUR(e.paid_at);

INSERT INTO statistics_preagg_hourly (period_type, period_key, window_id, stat_hour, paid_quantity)
SELECT 'MONTH', DATE_FORMAT(e.paid_at, '%Y-%m'), e.window_id, HOUR(e.paid_at), COALESCE(SUM(i.quantity), 0)
FROM statistics_sales_events AS e
         JOIN statistics_sales_event_items AS i ON i.event_id = e.event_id
WHERE e.paid_at < DATE_FORMAT(CURDATE(), '%Y-%m-01')
GROUP BY DATE_FORMAT(e.paid_at, '%Y-%m'), e.window_id, HOUR(e.paid_at)
ON DUPLICATE KEY UPDATE paid_quantity = VALUES(paid_quantity);

-- ========== 菜品排行：DAY ==========
-- 菜名快照取「同一自然日 + 同一档口 + 同一菜品」内最近一笔支付明细（paid_at DESC, item_id DESC），
-- 与 Java 定时物化及实时排行口径一致；不能取全量最新，否则历史日会显示成最新菜名。
INSERT INTO statistics_preagg_product (period_type, period_key, window_id, product_id, paid_quantity, gross_amount,
                                       missing_amount_items, product_name, latest_item_id, latest_paid_at)
SELECT 'DAY', g.day_key, g.window_id, g.product_id, g.paid_quantity, g.gross_amount,
       g.missing_amount_items, latest.product_name, latest.item_id, latest.paid_at
FROM (SELECT DATE_FORMAT(e.paid_at, '%Y-%m-%d') AS day_key,
             e.window_id,
             i.product_id,
             COALESCE(SUM(i.quantity), 0)                        AS paid_quantity,
             COALESCE(SUM(i.line_amount), 0)                     AS gross_amount,
             SUM(CASE WHEN i.line_amount IS NULL THEN 1 ELSE 0 END) AS missing_amount_items
      FROM statistics_sales_events AS e
               JOIN statistics_sales_event_items AS i ON i.event_id = e.event_id
      WHERE e.paid_at < CURDATE()
      GROUP BY DATE_FORMAT(e.paid_at, '%Y-%m-%d'), e.window_id, i.product_id) AS g
         JOIN (SELECT DATE_FORMAT(e.paid_at, '%Y-%m-%d') AS day_key,
                      e.window_id,
                      i.product_id,
                      i.product_name,
                      i.item_id,
                      e.paid_at,
                      ROW_NUMBER() OVER (
                          PARTITION BY DATE_FORMAT(e.paid_at, '%Y-%m-%d'), e.window_id, i.product_id
                          ORDER BY e.paid_at DESC, i.item_id DESC
                          ) AS rn
               FROM statistics_sales_events AS e
                        JOIN statistics_sales_event_items AS i ON i.event_id = e.event_id
               WHERE e.paid_at < CURDATE()) AS latest
              ON latest.day_key = g.day_key
                  AND latest.window_id = g.window_id
                  AND latest.product_id = g.product_id
                  AND latest.rn = 1;

-- ========== 菜品排行：MONTH ==========
INSERT INTO statistics_preagg_product (period_type, period_key, window_id, product_id, paid_quantity, gross_amount,
                                       missing_amount_items, product_name, latest_item_id, latest_paid_at)
SELECT 'MONTH', g.month_key, g.window_id, g.product_id, g.paid_quantity, g.gross_amount,
       g.missing_amount_items, latest.product_name, latest.item_id, latest.paid_at
FROM (SELECT DATE_FORMAT(e.paid_at, '%Y-%m') AS month_key,
             e.window_id,
             i.product_id,
             COALESCE(SUM(i.quantity), 0)                        AS paid_quantity,
             COALESCE(SUM(i.line_amount), 0)                     AS gross_amount,
             SUM(CASE WHEN i.line_amount IS NULL THEN 1 ELSE 0 END) AS missing_amount_items
      FROM statistics_sales_events AS e
               JOIN statistics_sales_event_items AS i ON i.event_id = e.event_id
      WHERE e.paid_at < DATE_FORMAT(CURDATE(), '%Y-%m-01')
      GROUP BY DATE_FORMAT(e.paid_at, '%Y-%m'), e.window_id, i.product_id) AS g
         JOIN (SELECT DATE_FORMAT(e.paid_at, '%Y-%m') AS month_key,
                      e.window_id,
                      i.product_id,
                      i.product_name,
                      i.item_id,
                      e.paid_at,
                      ROW_NUMBER() OVER (
                          PARTITION BY DATE_FORMAT(e.paid_at, '%Y-%m'), e.window_id, i.product_id
                          ORDER BY e.paid_at DESC, i.item_id DESC
                          ) AS rn
               FROM statistics_sales_events AS e
                        JOIN statistics_sales_event_items AS i ON i.event_id = e.event_id
               WHERE e.paid_at < DATE_FORMAT(CURDATE(), '%Y-%m-01')) AS latest
              ON latest.month_key = g.month_key
                  AND latest.window_id = g.window_id
                  AND latest.product_id = g.product_id
                  AND latest.rn = 1;

-- ========== 支付渠道：DAY ==========
INSERT INTO statistics_preagg_channel (period_type, period_key, window_id, channel_code, order_count, gross_amount)
SELECT 'DAY', DATE_FORMAT(e.paid_at, '%Y-%m-%d'), e.window_id,
       CASE WHEN e.channel_code IS NULL OR TRIM(e.channel_code) = '' THEN 'UNKNOWN' ELSE TRIM(e.channel_code) END,
       COUNT(*), COALESCE(SUM(e.payable_amount), 0)
FROM statistics_sales_events AS e
WHERE e.paid_at < CURDATE()
GROUP BY DATE_FORMAT(e.paid_at, '%Y-%m-%d'), e.window_id,
         CASE WHEN e.channel_code IS NULL OR TRIM(e.channel_code) = '' THEN 'UNKNOWN' ELSE TRIM(e.channel_code) END;

INSERT INTO statistics_preagg_channel (period_type, period_key, window_id, channel_code, paid_quantity)
SELECT 'DAY', DATE_FORMAT(e.paid_at, '%Y-%m-%d'), e.window_id,
       CASE WHEN e.channel_code IS NULL OR TRIM(e.channel_code) = '' THEN 'UNKNOWN' ELSE TRIM(e.channel_code) END,
       COALESCE(SUM(i.quantity), 0)
FROM statistics_sales_events AS e
         JOIN statistics_sales_event_items AS i ON i.event_id = e.event_id
WHERE e.paid_at < CURDATE()
GROUP BY DATE_FORMAT(e.paid_at, '%Y-%m-%d'), e.window_id,
         CASE WHEN e.channel_code IS NULL OR TRIM(e.channel_code) = '' THEN 'UNKNOWN' ELSE TRIM(e.channel_code) END
ON DUPLICATE KEY UPDATE paid_quantity = VALUES(paid_quantity);

-- ========== 支付渠道：MONTH ==========
INSERT INTO statistics_preagg_channel (period_type, period_key, window_id, channel_code, order_count, gross_amount)
SELECT 'MONTH', DATE_FORMAT(e.paid_at, '%Y-%m'), e.window_id,
       CASE WHEN e.channel_code IS NULL OR TRIM(e.channel_code) = '' THEN 'UNKNOWN' ELSE TRIM(e.channel_code) END,
       COUNT(*), COALESCE(SUM(e.payable_amount), 0)
FROM statistics_sales_events AS e
WHERE e.paid_at < DATE_FORMAT(CURDATE(), '%Y-%m-01')
GROUP BY DATE_FORMAT(e.paid_at, '%Y-%m'), e.window_id,
         CASE WHEN e.channel_code IS NULL OR TRIM(e.channel_code) = '' THEN 'UNKNOWN' ELSE TRIM(e.channel_code) END;

INSERT INTO statistics_preagg_channel (period_type, period_key, window_id, channel_code, paid_quantity)
SELECT 'MONTH', DATE_FORMAT(e.paid_at, '%Y-%m'), e.window_id,
       CASE WHEN e.channel_code IS NULL OR TRIM(e.channel_code) = '' THEN 'UNKNOWN' ELSE TRIM(e.channel_code) END,
       COALESCE(SUM(i.quantity), 0)
FROM statistics_sales_events AS e
         JOIN statistics_sales_event_items AS i ON i.event_id = e.event_id
WHERE e.paid_at < DATE_FORMAT(CURDATE(), '%Y-%m-01')
GROUP BY DATE_FORMAT(e.paid_at, '%Y-%m'), e.window_id,
         CASE WHEN e.channel_code IS NULL OR TRIM(e.channel_code) = '' THEN 'UNKNOWN' ELSE TRIM(e.channel_code) END
ON DUPLICATE KEY UPDATE paid_quantity = VALUES(paid_quantity);

-- ========== 物化范围与版本 ==========
SET @first_date = (SELECT MIN(d)
                   FROM (SELECT DATE(MIN(paid_at)) AS d
                         FROM statistics_sales_events
                         WHERE paid_at < CURDATE()
                         UNION ALL
                         SELECT DATE(MIN(refunded_at)) AS d
                         FROM statistics_refund_events
                         WHERE refunded_at < CURDATE()) AS t);
SET @yesterday = DATE_SUB(CURDATE(), INTERVAL 1 DAY);

-- 兼容元数据行尚未初始化的环境：先确保单行存在，再由下方 UPDATE 写入物化范围。
INSERT IGNORE INTO statistics_preagg_meta (meta_id, version) VALUES (1, 0);

UPDATE statistics_preagg_meta
SET first_materialized_date = @first_date,
    last_materialized_date  = IF(@first_date IS NULL, NULL, @yesterday),
    version                 = version + 1,
    last_reconciled_at      = NULL,
    last_diff_count         = 0
WHERE meta_id = 1;

COMMIT;
