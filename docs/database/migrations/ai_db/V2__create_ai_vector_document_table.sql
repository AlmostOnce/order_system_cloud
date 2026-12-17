-- AI 向量文档登记表：记录每个已写入 Milvus 的向量文档对应的源数据与向量化配置。
--
-- 为什么需要这张表：Spring AI 2.1.0 的 MilvusVectorStore 只提供 insert 与 delete，
-- 不提供按主键 upsert，也无法从 Milvus 侧高效枚举全部元数据做差量比对。菜品同步
-- 需要回答三个问题：哪些菜品未变化可以跳过、哪些菜品已下架需要删除、当前向量是用
-- 哪个模型/维度/文本结构生成的。把这些事实登记在 ai_db 中，同步流程即可先对比
-- 登记表再决定是否调用 embedding，避免每次都全量重算 1024 维向量。
--
-- 本表只是向量索引的“同步账本”，不是业务事实来源：菜品名称、价格、上下架状态仍以
-- product-service 的数据库为准。登记表与 Milvus 之间不存在跨库事务，任何一步失败都
-- 通过幂等重跑修复：删除顺序为先删登记行再删向量再写新向量，确保中途失败后下一轮
-- 同步会认为该文档“未登记”而重新写入，不会因为旧登记仍在而误跳过。
--
-- 脚本幂等，可重复执行；第一条可执行语句固定为 SET NAMES utf8mb4，避免中文注释
-- 被客户端按 latin1 解释后形成双重编码乱码。
SET NAMES utf8mb4;

USE ai_db;

CREATE TABLE IF NOT EXISTS ai_vector_document
(
    id                  BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '自增主键',
    collection_name     VARCHAR(64)     NOT NULL COMMENT 'Milvus 集合名，切换集合时新旧记录互不干扰',
    source_type         VARCHAR(32)     NOT NULL COMMENT '向量来源类型，当前仅 menu_product',
    source_id           BIGINT UNSIGNED NOT NULL COMMENT '来源业务主键，menu_product 时为 productId',
    doc_id              VARCHAR(36)     NOT NULL COMMENT 'Milvus 主键 doc_id，与 Milvus 集合主键一致，最多 36 字符',
    content_hash        CHAR(64)        NOT NULL COMMENT '向量化文本的 SHA-256 十六进制摘要，用于判断菜品内容是否变化',
    embedding_model     VARCHAR(128)    NOT NULL COMMENT '生成该向量时使用的 embedding 模型名，如 bge-m3',
    embedding_dimension INT UNSIGNED    NOT NULL COMMENT '生成该向量时的维度，必须与集合 embedding 维度一致',
    schema_version      VARCHAR(32)     NOT NULL DEFAULT 'v1' COMMENT '向量文本与元数据结构版本，结构升级时递增以触发重建',
    created_at          DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '首次写入登记的时间',
    updated_at          DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
        ON UPDATE CURRENT_TIMESTAMP(3) COMMENT '最近一次成功同步的时间',
    PRIMARY KEY (id),
    -- 同一集合内 doc_id 唯一：它同时是 Milvus 主键，重复登记会让差量比对失真。
    UNIQUE KEY uk_ai_vector_document_collection_doc (collection_name, doc_id),
    -- 按来源定位单个业务对象的向量登记，便于后续按菜品删除或排查。
    KEY idx_ai_vector_document_source (collection_name, source_type, source_id),
    -- 模型或维度切换后按该索引快速查出需要重建的旧记录。
    KEY idx_ai_vector_document_model (collection_name, embedding_model, embedding_dimension)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci
  COMMENT = 'AI 向量文档登记：Milvus 入库账本与内容哈希';
