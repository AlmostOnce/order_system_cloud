SET NAMES utf8mb4;

USE ai_db;

-- 大文档（诗词数据集等）单篇可展开上千块，embedding 写入耗时以分钟计。
-- 管理端需要看到「已经写到哪」，因此在台账上记录百分比与总块数，由索引服务按批次更新。
-- index_progress 只在 INDEXING 期间有意义；结束为 READY 时固定 100，失败或待处理恢复 0。
-- chunk_total 是本次解析出的块总数；chunk_count 在 INDEXING 期间表示已写入块数，成功后为最终块数。
ALTER TABLE ai_knowledge_document
    ADD COLUMN index_progress TINYINT UNSIGNED NOT NULL DEFAULT 0
        COMMENT '当前索引进度百分比，0-100' AFTER index_status,
    ADD COLUMN chunk_total INT UNSIGNED NOT NULL DEFAULT 0
        COMMENT '本次索引解析出的文本块总数' AFTER chunk_count,
    MODIFY COLUMN chunk_count INT UNSIGNED NOT NULL DEFAULT 0
        COMMENT '已写入的文本块数量，索引成功后为最终块数';
