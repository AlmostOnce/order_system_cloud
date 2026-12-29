SET NAMES utf8mb4;
SET time_zone = '+08:00';

-- 统计库 P3 扩展：管理端报表日/月预聚合表与物化元数据。
--
-- 设计说明：
-- 1. 预聚合是事实表的派生读模型，不是新的事实来源：唯一事实仍是
--    statistics_sales_events / statistics_sales_event_items / statistics_refund_events。
--    预聚合只用于加速长区间报表查询，区间未被物化覆盖或未按自然日对齐时仍回退实时明细聚合。
-- 2. 四张预聚合表按维度拆分，统一用 period_type 区分日/月周期：
--    - DAY：period_key 为 YYYY-MM-DD，只物化已结束的自然日；
--    - MONTH：period_key 为 YYYY-MM，只在该自然月全部日期物化完成后重算。
--    statistics_preagg_sales 承载支付与退款；statistics_preagg_hourly 承载时段；
--    statistics_preagg_product 承载菜品；statistics_preagg_channel 承载支付渠道。
-- 3. 口径与实时报表完全一致：
--    - 支付按 paid_at（首次支付时间）归属周期，退款按 refunded_at（退款完成时间）归属周期；
--    - 退款不冲减销售额与份数，净额 = 区间销售额 - 区间退款金额；
--    - 渠道空值统一归入 UNKNOWN；菜品 gross_amount 仅累计非空 line_amount，
--      missing_amount_items 记录行金额缺失明细条数，用于 amountComplete 判断；
--    - 同一订单跨周期退款时，各周期 refund_order_count 只在周期内按订单去重，
--      跨周期区间不直接累加该列，由报表服务用退款事实表重新计算区间去重订单数。
-- 4. 物化元数据 statistics_preagg_meta 固定单行（meta_id=1）：
--    first_materialized_date / last_materialized_date 标记已完整物化的自然日闭区间，
--    只有区间完全落在 [first, last] 且两端均为自然日零点时，报表才允许走预聚合；
--    version 每次物化/重建/修复后递增，用于让管理端报表短时缓存失效。
-- 5. 脚本可重复执行：CREATE TABLE IF NOT EXISTS，元数据使用 INSERT IGNORE，不修改事实表。
--    全量重建见同目录 rebuild_preagg.sql；日常增量、回填与对账由 statistics-service 定时任务完成。

USE statistics_db;

CREATE TABLE IF NOT EXISTS statistics_preagg_sales
(
    period_type        VARCHAR(8) NOT NULL COMMENT '聚合周期：DAY 自然日、MONTH 自然月',
    period_key         VARCHAR(10) NOT NULL COMMENT '周期键：DAY 为 YYYY-MM-DD，MONTH 为 YYYY-MM',
    window_id          BIGINT UNSIGNED NOT NULL COMMENT '档口主键快照',
    order_count        BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '周期内已支付订单数（首次支付时间归属）',
    gross_amount       DECIMAL(14, 2) NOT NULL DEFAULT 0.00 COMMENT '周期内已支付订单应付金额合计，退款不冲减',
    paid_quantity      BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '周期内已支付原始购买份数，退款不冲减',
    refund_amount      DECIMAL(14, 2) NOT NULL DEFAULT 0.00 COMMENT '周期内完成退款的金额合计（退款完成时间归属）',
    refund_order_count BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '周期内发生退款的订单数，仅周期内按订单去重，跨周期不可直接累加',
    updated_at         DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '预聚合行最后物化时间',
    PRIMARY KEY (period_type, period_key, window_id),
    KEY idx_preagg_sales_window (period_type, window_id, period_key)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci
    COMMENT = '管理端报表支付与退款日/月预聚合表，派生自统计事实表，可重建';

CREATE TABLE IF NOT EXISTS statistics_preagg_hourly
(
    period_type   VARCHAR(8) NOT NULL COMMENT '聚合周期：DAY 自然日、MONTH 自然月',
    period_key    VARCHAR(10) NOT NULL COMMENT '周期键：DAY 为 YYYY-MM-DD，MONTH 为 YYYY-MM',
    window_id     BIGINT UNSIGNED NOT NULL COMMENT '档口主键快照',
    stat_hour     TINYINT UNSIGNED NOT NULL COMMENT '支付时间所在小时（0-23，按会话时区 UTC+8 解释）',
    order_count   BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '该小时已支付订单数',
    gross_amount  DECIMAL(14, 2) NOT NULL DEFAULT 0.00 COMMENT '该小时应付金额合计，退款不冲减',
    paid_quantity BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '该小时原始购买份数，退款不冲减',
    updated_at    DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '预聚合行最后物化时间',
    PRIMARY KEY (period_type, period_key, window_id, stat_hour),
    KEY idx_preagg_hourly_period (period_type, period_key, stat_hour)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci
    COMMENT = '管理端时段分布日/月预聚合表，派生自统计事实表，可重建';

CREATE TABLE IF NOT EXISTS statistics_preagg_product
(
    period_type           VARCHAR(8) NOT NULL COMMENT '聚合周期：DAY 自然日、MONTH 自然月',
    period_key            VARCHAR(10) NOT NULL COMMENT '周期键：DAY 为 YYYY-MM-DD，MONTH 为 YYYY-MM',
    window_id             BIGINT UNSIGNED NOT NULL COMMENT '档口主键快照',
    product_id            BIGINT UNSIGNED NOT NULL COMMENT '菜品主键快照',
    paid_quantity         BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '周期内该菜品原始购买份数，退款不冲减',
    gross_amount          DECIMAL(14, 2) NOT NULL DEFAULT 0.00 COMMENT '周期内明细行金额合计，仅累计非空 line_amount',
    missing_amount_items  BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '周期内缺少行金额的明细条数，用于判定 amountComplete',
    product_name          VARCHAR(255) NOT NULL COMMENT '周期内最近一次支付明细的菜品名称快照',
    latest_item_id        BIGINT UNSIGNED NOT NULL COMMENT '最近一次名称快照对应的订单明细主键',
    latest_paid_at        DATETIME NOT NULL COMMENT '周期内最近一笔支付时间，跨周期合并名称时按它排序',
    updated_at            DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '预聚合行最后物化时间',
    PRIMARY KEY (period_type, period_key, window_id, product_id),
    KEY idx_preagg_product_period (period_type, period_key, window_id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci
    COMMENT = '管理端菜品排行日/月预聚合表，派生自统计事实表，可重建';

CREATE TABLE IF NOT EXISTS statistics_preagg_channel
(
    period_type   VARCHAR(8) NOT NULL COMMENT '聚合周期：DAY 自然日、MONTH 自然月',
    period_key    VARCHAR(10) NOT NULL COMMENT '周期键：DAY 为 YYYY-MM-DD，MONTH 为 YYYY-MM',
    window_id     BIGINT UNSIGNED NOT NULL COMMENT '档口主键快照',
    channel_code  VARCHAR(32) NOT NULL COMMENT '支付渠道编码，空值统一归入 UNKNOWN',
    order_count   BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '该渠道已支付订单数',
    gross_amount  DECIMAL(14, 2) NOT NULL DEFAULT 0.00 COMMENT '该渠道应付金额合计，退款不冲减',
    paid_quantity BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '该渠道原始购买份数，退款不冲减',
    updated_at    DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '预聚合行最后物化时间',
    PRIMARY KEY (period_type, period_key, window_id, channel_code),
    KEY idx_preagg_channel_period (period_type, period_key, channel_code)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci
    COMMENT = '管理端支付渠道分布日/月预聚合表，派生自统计事实表，可重建';

CREATE TABLE IF NOT EXISTS statistics_preagg_meta
(
    meta_id                TINYINT UNSIGNED NOT NULL COMMENT '固定单行主键，当前值为 1',
    first_materialized_date DATE NULL COMMENT '已完整物化的最早自然日（含）；无已结束事实日时为空',
    last_materialized_date  DATE NULL COMMENT '已完整物化的最晚自然日（含）；只推进到已结束的自然日',
    version                BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '每次物化/重建/修复后递增，用于报表缓存失效',
    last_reconciled_at     DATETIME NULL COMMENT '最近一次与事实表对账时间',
    last_diff_count        INT UNSIGNED NOT NULL DEFAULT 0 COMMENT '最近一次对账发现的差异项数',
    updated_at             DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '元数据最后变更时间',
    PRIMARY KEY (meta_id)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci
    COMMENT = '管理端报表预聚合物化范围与版本元数据';

INSERT IGNORE INTO statistics_preagg_meta (meta_id, version) VALUES (1, 0);

-- 统计库账号已由 V1 授予 statistics_db.* 的读写权限，此处重复声明保证新环境可独立执行本脚本。
GRANT SELECT, INSERT, UPDATE, DELETE ON statistics_db.* TO 'statistics_service'@'%';
FLUSH PRIVILEGES;
