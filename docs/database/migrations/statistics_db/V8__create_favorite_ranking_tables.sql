-- 学生端收藏榜单统计表：收藏当前状态投影、收藏/取消事件事实与回填进度元数据。
-- 只新增统计库表，不修改既有销量与退款表；所有写入均来自 statistics-service 消费或内部回填。
-- 幂等说明：CREATE TABLE IF NOT EXISTS 可重复执行；不修改已有数据。
-- 第一条可执行语句固定客户端字符集，避免中文注释被二次编码。
SET NAMES utf8mb4;

USE statistics_db;

CREATE TABLE IF NOT EXISTS statistics_favorite_states
(
    product_id      BIGINT UNSIGNED NOT NULL COMMENT '菜品编号（仅PRODUCT收藏，不含窗口收藏）',
    user_hash       CHAR(64)        NOT NULL COMMENT 'HMAC-SHA256去重用户哈希，不保存明文用户编号',
    source_version  BIGINT UNSIGNED NOT NULL DEFAULT 0 COMMENT '来源outbox自增编号；历史快照无事件时可为0',
    active          TINYINT(1)      NOT NULL COMMENT '当前是否仍收藏：1收藏、0已取消（保留取消墓碑防乱序复活）',
    changed_at      DATETIME(3)     NOT NULL COMMENT '最近一次状态变更业务时间，按UTC+8解释',
    created_at      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '统计库首次记录该关系时间',
    updated_at      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '统计行最后更新时间',
    PRIMARY KEY (product_id, user_hash),
    KEY idx_fav_state_active_product (active, product_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='菜品收藏当前状态投影，用于总榜当前净收藏人数';

CREATE TABLE IF NOT EXISTS statistics_favorite_events
(
    event_id        VARCHAR(40)     NOT NULL COMMENT '稳定收藏事件键，格式favorite:{outbox自增id}',
    source_version  BIGINT UNSIGNED NOT NULL COMMENT 'outbox自增编号，作为状态更新数值版本',
    product_id      BIGINT UNSIGNED NOT NULL COMMENT '被收藏菜品编号，仅记录PRODUCT类型',
    user_hash       CHAR(64)        NOT NULL COMMENT 'HMAC-SHA256去重用户哈希',
    active          TINYINT(1)      NOT NULL COMMENT '本次事件动作：1收藏、0取消；月/周新增只统计active=1',
    changed_at      DATETIME(3)     NOT NULL COMMENT '用户库发件箱记录的业务变更时间，UTC+8',
    created_at      DATETIME        NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '统计服务落库时间',
    PRIMARY KEY (event_id),
    UNIQUE KEY uk_fav_event_version (source_version),
    KEY idx_fav_event_window (active, changed_at, product_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='收藏与取消不可变事件事实，用于自然月/自然周新增收藏去重人数';

CREATE TABLE IF NOT EXISTS statistics_favorite_backfill_meta
(
    meta_id               TINYINT UNSIGNED NOT NULL COMMENT '固定单行主键，值为1',
    last_event_id         BIGINT UNSIGNED  NOT NULL DEFAULT 0 COMMENT '已从outbox回放到的事件自增编号上界',
    snapshot_completed    TINYINT(1)       NOT NULL DEFAULT 0 COMMENT '当前有效收藏快照是否已补齐（用于老收藏sourceVersion=0）',
    backfill_completed_at DATETIME         NULL DEFAULT NULL COMMENT '首次全量回填完成时间，空表示尚未完成',
    updated_at            DATETIME         NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '元数据更新时间',
    PRIMARY KEY (meta_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='收藏榜历史回填进度元数据';

-- 初始化固定单行元数据；重复执行时保留已有进度。
INSERT IGNORE INTO statistics_favorite_backfill_meta (meta_id) VALUES (1);
