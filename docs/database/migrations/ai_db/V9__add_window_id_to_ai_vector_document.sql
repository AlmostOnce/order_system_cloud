-- 菜单向量登记表补充窗口维度。
--
-- 设计要点：
--   1. 向量同步的增量单位是「窗口」：窗口停用或改名后，商品服务的可检索窗口列表
--      里已经没有这个窗口，回查商品快照只会拿到空列表，无法反过来推算出该窗口曾经
--      登记过哪些 docId。没有窗口列，窗口级删除就只能等每日全量对账，期间语义检索
--      仍会召回已停用窗口的菜品。
--   2. 列允许为 NULL：历史行回填需要 product-service 的数据，迁移脚本不跨库取数。
--      部署后执行一次 POST /ai/vectors/menu/sync?force=true，由同步流程在写登记时
--      补齐；回填完成前窗口级删除只对已带窗口的新行生效，旧行由每日全量对账收敛。
--   3. 只新增列与索引，不改既有列定义、不动唯一键 (collection_name, doc_id)，
--      对现有全量差量同步完全兼容：旧代码不查该列也能正常工作。
--
-- 全部语句先按 information_schema 判断再执行，重复执行不会报错。
-- 第一条可执行语句固定为 SET NAMES utf8mb4，避免中文注释被客户端按 latin1
-- 解释后形成双重编码乱码；执行时还需带 --default-character-set=utf8mb4。
SET NAMES utf8mb4;

USE ai_db;

-- 新增窗口列：menu_product 来源时对应 product-service 的 windowId，
-- 其它来源（如 test_ingest）保持 NULL，不参与窗口级删除。
SET @ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns
                     WHERE table_schema = DATABASE()
                       AND table_name = 'ai_vector_document'
                       AND column_name = 'window_id'),
              'SELECT 1',
              'ALTER TABLE ai_vector_document ADD COLUMN window_id BIGINT UNSIGNED NULL COMMENT ''菜品所属档口 ID；窗口级增量删除与按窗口反查登记行的定位依据，测试向量为 NULL'' AFTER source_id');
PREPARE ai_vector_document_ddl FROM @ddl;
EXECUTE ai_vector_document_ddl;
DEALLOCATE PREPARE ai_vector_document_ddl;

-- 窗口维度索引：窗口级刷新按 (集合, 来源类型, 窗口) 一次取出该窗口的全部登记行，
-- 用于计算「该窗口下已消失的菜品」；顺序与查询条件一致，避免全表扫描登记表。
SET @ddl = IF(EXISTS(SELECT 1 FROM information_schema.statistics
                     WHERE table_schema = DATABASE()
                       AND table_name = 'ai_vector_document'
                       AND index_name = 'idx_ai_vector_document_window'),
              'SELECT 1',
              'ALTER TABLE ai_vector_document ADD KEY idx_ai_vector_document_window (collection_name, source_type, window_id)');
PREPARE ai_vector_document_ddl FROM @ddl;
EXECUTE ai_vector_document_ddl;
DEALLOCATE PREPARE ai_vector_document_ddl;
