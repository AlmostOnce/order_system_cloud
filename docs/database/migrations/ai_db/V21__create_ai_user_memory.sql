-- P2-6 长期偏好语义记忆台账表（L3）。
-- 注意：运行时 ai_service 账号仅拥有 SELECT/INSERT/UPDATE/DELETE，没有 CREATE 权限。
-- 本脚本必须由具备 ai_db DDL 与 GRANT 权限的管理员账号（如 root）执行。
SET NAMES utf8mb4;

USE ai_db;

CREATE TABLE IF NOT EXISTS ai_user_memory
(
    id                  BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    user_id             BIGINT          NOT NULL COMMENT '用户内部编号，只由登录上下文注入，不接受请求体传入',
    memory_type         VARCHAR(32)     NOT NULL DEFAULT 'EXPLICIT_PREFERENCE' COMMENT '记忆类型，当前仅允许 EXPLICIT_PREFERENCE',
    content             VARCHAR(255)    NOT NULL COMMENT '记忆正文，业务上限 120 字，写入前已脱敏并拒绝敏感信息与指令性句式',
    source              VARCHAR(32)     NOT NULL COMMENT '写入来源，仅允许 USER_STATEMENT/BUSINESS_CONFIRMED/ADMIN，禁止 MODEL_INFERRED',
    confidence          DECIMAL(4, 3)   NOT NULL DEFAULT 1.000 COMMENT '置信度 0~1，用户显式表达与确认固定 1.000',
    content_hash        CHAR(64)        NOT NULL COMMENT '正文 SHA-256，用于同一用户相同内容去重',
    collection_name     VARCHAR(64)     NOT NULL DEFAULT 'ai_user_memory_v1' COMMENT '独立 Milvus 集合名，与菜单/知识库/工单集合隔离',
    doc_id              VARCHAR(64)     NOT NULL COMMENT 'Milvus 向量主键，写入台账时预生成 UUID，避免向量残留无法定位',
    embedding_model     VARCHAR(128)    NOT NULL DEFAULT '' COMMENT '生成向量使用的 embedding 模型',
    embedding_dimension INT UNSIGNED    NOT NULL DEFAULT 0 COMMENT '向量维度',
    status              VARCHAR(16)     NOT NULL DEFAULT 'PENDING' COMMENT '状态：PENDING 待写向量 / ACTIVE 已生效 / DELETING 注销删除待重试',
    expires_at          DATETIME(3)     NOT NULL COMMENT '固定过期时间（默认 90 天），不随召回续期',
    created_at          DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at          DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '最近更新时间',
    PRIMARY KEY (id),
    UNIQUE KEY uk_ai_user_memory_user_hash (user_id, content_hash),
    KEY idx_ai_user_memory_user (user_id),
    KEY idx_ai_user_memory_expires (expires_at),
    KEY idx_ai_user_memory_status (status),
    CONSTRAINT chk_ai_user_memory_type CHECK (memory_type IN ('EXPLICIT_PREFERENCE')),
    CONSTRAINT chk_ai_user_memory_source CHECK (source IN ('USER_STATEMENT', 'BUSINESS_CONFIRMED', 'ADMIN')),
    CONSTRAINT chk_ai_user_memory_status CHECK (status IN ('PENDING', 'ACTIVE', 'DELETING'))
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci
  COMMENT = 'AI 长期偏好记忆台账：仅存用户显式表达或确认的偏好，固定过期，支持单条/全部/注销删除';

-- 确保运行时服务账号获得本表 DML 权限（GRANT 本身幂等，重复执行不会报错）。
GRANT SELECT, INSERT, UPDATE, DELETE ON ai_db.ai_user_memory TO 'ai_service'@'%';
