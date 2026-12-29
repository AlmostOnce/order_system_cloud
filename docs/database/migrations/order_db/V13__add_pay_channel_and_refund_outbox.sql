SET NAMES utf8mb4;

-- 订单库 P2 扩展：支付渠道快照与退款完成事件 outbox。
--
-- 背景与设计：
-- 1. orders.pay_channel 记录订单首次支付成功时的支付渠道编码（如 BALANCE / MOCK），
--    由支付服务回调订单服务时携带。只写一次，后续退款、重复回调都不回写，保证同一订单渠道口径稳定。
-- 2. 历史订单该列为 NULL；本脚本从 payment_db.payments 中 status = 'SUCCESS' 且成功时间与订单
--    paid_at 一致的支付单回填，查不到则保留 NULL，统计侧按 UNKNOWN 归类，不猜测渠道。
-- 3. order_refund_outbox 保存退款完成事件（主题 order-refunded-v1）的待发布记录：
--    event_id 固定为 order-refunded:{refundId}，refund_id 唯一，保证同一退款单只产生一条事件；
--    与退款单置 SUCCESS 处于同一本地事务，写失败则整体回滚，由幂等重试补齐。
-- 4. 脚本可重复执行：加列前检查 information_schema，建表用 IF NOT EXISTS，回填只更新仍为 NULL 的行。
-- 5. 只新增列、新增表与回填渠道快照，不修改任何订单金额、状态、库存或退款数据。

USE order_db;

-- 条件加列：MySQL 不支持 ADD COLUMN IF NOT EXISTS，用 information_schema 判断后动态执行。
SET @pay_channel_column_exists = (
    SELECT COUNT(*)
    FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA = 'order_db'
      AND TABLE_NAME = 'orders'
      AND COLUMN_NAME = 'pay_channel'
);
SET @pay_channel_ddl = IF(
        @pay_channel_column_exists = 0,
        'ALTER TABLE orders ADD COLUMN pay_channel VARCHAR(32) NULL COMMENT ''首次支付成功时的支付渠道编码快照，历史订单为空'' AFTER paid_at',
        'SELECT 1'
    );
PREPARE pay_channel_stmt FROM @pay_channel_ddl;
EXECUTE pay_channel_stmt;
DEALLOCATE PREPARE pay_channel_stmt;

-- 退款完成事件 outbox：待发布行由定时发布器租约后发送到消息队列。
CREATE TABLE IF NOT EXISTS order_refund_outbox
(
    event_id        VARCHAR(80) NOT NULL COMMENT '稳定事件键：order-refunded:{refundId}',
    refund_id       BIGINT UNSIGNED NOT NULL COMMENT '退款单主键，同一退款单只允许一条事件',
    payload         JSON NOT NULL COMMENT '事件体快照，含订单、档口、菜品、份数、金额与退款完成时间',
    attempts        BIGINT NOT NULL DEFAULT 0 COMMENT '已尝试发布次数，用于退避与排查',
    next_attempt_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '下次允许发布的时间',
    published_at    DATETIME NULL COMMENT '发布成功时间，空表示待发布',
    last_error      VARCHAR(200) NULL COMMENT '最近一次发布失败原因摘要',
    created_at      DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '事件落库时间',
    PRIMARY KEY (event_id),
    UNIQUE KEY uk_refund_outbox_refund (refund_id),
    KEY idx_refund_outbox_pending (published_at, next_attempt_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci
    COMMENT = '退款完成事件 outbox，与退款单 SUCCESS 状态同事务写入';

-- 历史支付渠道回填：只更新 pay_channel 为空且存在成功支付单的订单。
-- 以 success_time = paid_at 对齐首次支付事实，避免订单重复支付场景下取错支付单。
UPDATE order_db.orders AS o
    JOIN (SELECT order_id, success_time, MIN(channel_code) AS channel_code
          FROM payment_db.payments
          WHERE status = 'SUCCESS'
            AND success_time IS NOT NULL
          GROUP BY order_id, success_time) AS p
    ON p.order_id = o.order_id
       AND p.success_time = o.paid_at
SET o.pay_channel = p.channel_code
WHERE o.pay_channel IS NULL
  AND o.paid_at IS NOT NULL;

-- 本脚本只新增结构并回填快照，不提供自动破坏性回退；如需回退需人工确认新代码已下线后再处理。
