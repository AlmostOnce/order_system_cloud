SET NAMES utf8mb4;

-- 统计库 P2 扩展：退款完成事件事实表。
--
-- 设计说明：
-- 1. 退款事件由订单服务退款完成（SUCCESS）时写入 outbox 并发布到 order-refunded-v1，
--    统计服务消费后落库本表，作为退款金额与退款单数的唯一事实来源。
-- 2. refund_id 为主键保证同一退款单只落一条；event_id 唯一用于识别重投。
--    重复消息逐字段比对一致时幂等吸收，不一致时抛异常交给重试/人工排查，不静默覆盖。
-- 3. 口径：退款按 refunded_at（退款完成时间）落入统计区间，不冲减原支付所在区间的销售额；
--    报表净额 = 区间内支付销售额 - 区间内退款金额。
-- 4. 表只追加不物理删除；退款被撤销/争议等状态变化不在本表回写，后续如需要单独建事件。
-- 5. 脚本可重复执行：CREATE TABLE IF NOT EXISTS，不修改已有数据。

USE statistics_db;

CREATE TABLE IF NOT EXISTS statistics_refund_events
(
    refund_id     BIGINT UNSIGNED NOT NULL COMMENT '退款单主键，来自订单服务 order_refunds.refund_id',
    event_id      VARCHAR(80) NOT NULL COMMENT '稳定事件键：order-refunded:{refundId}',
    order_id      BIGINT UNSIGNED NOT NULL COMMENT '所属订单主键快照',
    window_id     BIGINT UNSIGNED NOT NULL COMMENT '下单时所属窗口主键快照',
    product_id    BIGINT UNSIGNED NOT NULL COMMENT '退款菜品主键快照',
    product_name  VARCHAR(255) NOT NULL COMMENT '退款菜品名称快照',
    quantity      INT UNSIGNED NOT NULL COMMENT '退款份数',
    amount        DECIMAL(12,2) NOT NULL COMMENT '退款金额，与订单/支付侧退款事实一致',
    refunded_at   DATETIME NOT NULL COMMENT '退款完成时间，按此时点归属统计区间',
    event_version SMALLINT UNSIGNED NOT NULL COMMENT '事件格式版本，供历史兼容与排查',
    created_at    DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '统计服务首次持久化事件时间',
    PRIMARY KEY (refund_id),
    UNIQUE KEY uk_statistics_refund_event (event_id),
    KEY idx_statistics_refund_refunded_at (refunded_at, window_id),
    KEY idx_statistics_refund_order (order_id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci
    COMMENT = '退款完成事件事实表，用于退款金额与净额统计';

-- 统计库账号已由 V1 授予 statistics_db.* 的读写权限，此处重复声明保证新环境可独立执行本脚本。
GRANT SELECT, INSERT, UPDATE, DELETE ON statistics_db.* TO 'statistics_service'@'%';
FLUSH PRIVILEGES;
