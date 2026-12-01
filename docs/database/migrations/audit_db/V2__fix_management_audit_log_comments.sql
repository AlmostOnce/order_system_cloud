-- 修复管理操作审计流水的列注释与表注释编码。
--
-- 首次执行 V1 时客户端连接字符集不是 utf8mb4，脚本里的中文注释被按 latin1
-- 解释一次后又转存为 utf8mb4，落库成了双重编码乱码（「审计」的 UTF-8 字节
-- E5 AE A1 被逐字节当成 latin1 字符，变成 å®¡ 再以 UTF-8 存储）。
--
-- 本脚本只重写注释文字，不改变列类型、可空性、AUTO_INCREMENT 属性、索引与数据。
-- 表若为空可安全重复执行；有数据时同样安全，因为 MODIFY 沿用原类型。
--
-- SET NAMES 必不可少：缺了它，本次写入会以同样的错误编码落库，等于没修。
SET NAMES utf8mb4;

USE audit_db;

-- AUTO_INCREMENT 必须显式保留：MODIFY COLUMN 会按给出的完整定义重建列，
-- 漏写即丢失自增属性，audit_id 之后将无法插入。
ALTER TABLE management_audit_log
    MODIFY COLUMN audit_id      BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '审计流水主键',
    MODIFY COLUMN event_id      VARCHAR(64)     NOT NULL COMMENT '事件唯一标识，形如 服务名:UUID，幂等键',
    MODIFY COLUMN request_id    VARCHAR(64)     NULL COMMENT '同一次请求的串联标识',
    MODIFY COLUMN occurred_at   DATETIME(3)     NOT NULL COMMENT '动作发生时间（服务端时钟）',
    MODIFY COLUMN service_name  VARCHAR(32)     NOT NULL COMMENT '产生事件的服务',
    MODIFY COLUMN actor_user_id BIGINT UNSIGNED NULL COMMENT '操作者用户 ID；匿名场景为空',
    MODIFY COLUMN actor_role    VARCHAR(32)     NOT NULL COMMENT '操作者角色编码，未解析为 ANONYMOUS',
    MODIFY COLUMN action        VARCHAR(48)     NOT NULL COMMENT '动作码，如 REFUND_DECIDE',
    MODIFY COLUMN target_type   VARCHAR(32)     NOT NULL COMMENT '目标类型，如 REFUND',
    MODIFY COLUMN target_id     VARCHAR(64)     NULL COMMENT '目标标识',
    MODIFY COLUMN outcome       VARCHAR(16)     NOT NULL COMMENT 'SUCCESS / FAILURE',
    MODIFY COLUMN error_code    VARCHAR(64)     NULL COMMENT '失败时的业务错误码',
    MODIFY COLUMN before_state  JSON            NULL COMMENT '变更前关键字段（白名单）',
    MODIFY COLUMN after_state   JSON            NULL COMMENT '变更后关键字段（白名单）',
    MODIFY COLUMN client_ip     VARCHAR(45)     NULL COMMENT '来源 IP，兼容 IPv6',
    MODIFY COLUMN user_agent    VARCHAR(256)    NULL COMMENT '客户端标识，截断存储',
    COMMENT = '管理操作审计流水，只追加不修改';
