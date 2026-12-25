-- P2-5 用户画像摘要表（L2 派生画像快照）。
-- 注意：运行时 ai_service 账号仅拥有 SELECT/INSERT/UPDATE/DELETE，没有 CREATE 权限。
-- 本脚本必须由具备 ai_db DDL 与 GRANT 权限的管理员账号（如 root）执行。
SET NAMES utf8mb4;

USE ai_db;

CREATE TABLE IF NOT EXISTS ai_user_profile
(
    id                  BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    user_id             BIGINT          NOT NULL COMMENT '用户内部编号，一个用户一份画像快照',
    favorite_window_ids VARCHAR(255)    NOT NULL DEFAULT '' COMMENT '常点窗口内部编号，逗号分隔，最多 5 个',
    taste_tags          VARCHAR(255)    NOT NULL DEFAULT '' COMMENT '常点口味中文标签，逗号分隔，来自实选规格受控词表映射',
    price_band          VARCHAR(16)     NOT NULL DEFAULT '' COMMENT '常点价格带，按订单实付金额分桶众数计算',
    avoid_tags          VARCHAR(255)    NOT NULL DEFAULT '' COMMENT '忌口标签，逗号分隔；仅在存在用户显式忌口事实时写入，当前默认空',
    profile_summary     VARCHAR(255)    NOT NULL DEFAULT '' COMMENT '入模用画像摘要纯文本，业务上限 120 字符，不含手机号订单号等敏感信息',
    version             INT UNSIGNED    NOT NULL DEFAULT 1 COMMENT '画像版本，每次重算覆盖递增',
    source_window_at    DATETIME(3)     NULL COMMENT '本次统计的数据窗口截止时间',
    expires_at          DATETIME(3)     NULL COMMENT '画像失效时间，默认重算后 7 天；过期后不再入模并重新派生',
    created_at          DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '首次创建时间',
    updated_at          DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '最近更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_ai_user_profile_user (user_id),
    KEY idx_ai_user_profile_expires (expires_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci
  COMMENT = 'AI 用户画像快照：由真实订单派生，不存订单明细或联系方式，过期即不再入模';

-- 确保运行时服务账号获得本表 DML 权限（GRANT 本身幂等，重复执行不会报错）。
GRANT SELECT, INSERT, UPDATE, DELETE ON ai_db.ai_user_profile TO 'ai_service'@'%';
