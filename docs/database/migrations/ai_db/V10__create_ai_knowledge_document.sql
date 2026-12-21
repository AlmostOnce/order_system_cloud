SET NAMES utf8mb4;

USE ai_db;

-- 知识原件保存在文件服务，本表仅登记引用、版本和索引状态。
-- V9 已用于菜单窗口字段，因此知识文档使用 V10。
CREATE TABLE IF NOT EXISTS ai_knowledge_document
(
    id                   BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '知识文档主键',
    title                VARCHAR(200) NOT NULL COMMENT '文档标题，用于检索与来源引用',
    category             VARCHAR(64) NOT NULL DEFAULT 'general' COMMENT '知识分类，如规则、问答或指南',
    file_key             CHAR(32) NOT NULL COMMENT '文件服务中的原件键',
    file_name            VARCHAR(255) NOT NULL COMMENT '上传时的原始文件名',
    file_ext             VARCHAR(16) NOT NULL COMMENT '原件扩展名',
    file_sha256          CHAR(64) NOT NULL COMMENT '原件摘要，用于识别内容变化',
    file_size            BIGINT UNSIGNED NOT NULL COMMENT '原件大小，单位字节',
    doc_version          INT UNSIGNED NOT NULL DEFAULT 1 COMMENT '影响检索的文档内容版本',
    enabled              TINYINT NOT NULL DEFAULT 1 COMMENT '是否参与检索，1 启用，0 停用',
    index_status         VARCHAR(16) NOT NULL DEFAULT 'PENDING' COMMENT '索引状态，待处理、处理中、成功或失败',
    chunk_count          INT UNSIGNED NOT NULL DEFAULT 0 COMMENT '最近成功索引的文本块数量',
    index_schema_version VARCHAR(32) NULL COMMENT '最近成功索引使用的切分结构版本',
    embedding_model      VARCHAR(128) NULL COMMENT '最近成功索引使用的向量模型',
    embedding_dimension  INT UNSIGNED NULL COMMENT '最近成功索引的向量维度',
    last_error           VARCHAR(500) NULL COMMENT '最近一次索引失败原因摘要',
    last_indexed_at      DATETIME(3) NULL COMMENT '最近一次成功索引时间',
    retry_count          INT UNSIGNED NOT NULL DEFAULT 0 COMMENT '连续索引失败次数',
    created_by           BIGINT UNSIGNED NOT NULL COMMENT '创建文档的管理员编号',
    updated_by           BIGINT UNSIGNED NOT NULL COMMENT '最近修改文档的管理员编号',
    is_deleted           TINYINT NOT NULL DEFAULT 0 COMMENT '逻辑删除标记，1 已删除',
    created_at           DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '创建时间',
    updated_at           DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
                         ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '最近更新时间',
    PRIMARY KEY (id),
    -- 同一原件只登记一次，替换时更新原记录的文件键。
    UNIQUE KEY uk_ai_kb_doc_file_key (file_key),
    KEY idx_ai_kb_doc_status (is_deleted, enabled, index_status),
    KEY idx_ai_kb_doc_category (is_deleted, enabled, category)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci
  COMMENT = 'AI 知识文档及索引状态台账';
