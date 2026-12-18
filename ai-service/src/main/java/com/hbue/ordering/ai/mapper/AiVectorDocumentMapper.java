package com.hbue.ordering.ai.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hbue.ordering.ai.model.AiVectorDocumentDO;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * AI 向量文档登记表数据访问。
 *
 * <p>所有业务值一律通过 {@code #{...}} 参数绑定；批量删除的 IN 列表使用
 * {@code <script>} 与 {@code <foreach>} 生成占位符，不拼接 docId 值，避免 SQL 注入。
 * 调用方按分块大小控制列表长度，防止单条 SQL 过长。</p>
 *
 * <p>当前支持按集合读取全量登记、按集合与来源类型读取子集，以及按 docId 批量删除/写入；
 * 不支持按集合清空：同步流程必须逐批维护 Milvus 与登记表的一致性，不能出现登记已清空
 * 但向量残留。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
@Mapper
public interface AiVectorDocumentMapper extends BaseMapper<AiVectorDocumentDO> {

    /**
     * 查询指定集合的全部向量登记行。
     *
     * <p>菜品规模较小（当前为几十到几百条），一次性读出后与商品快照在内存中比对，
     * 比逐条查询更简单且避免多次数据库往返。集合切换后数据量若显著增长，再考虑
     * 按 sourceType 分页或流式读取。</p>
     *
     * @param collectionName Milvus 集合名
     * @return 该集合已登记的文档列表；无记录时为空列表
     */
    @Select("""
            SELECT id, collection_name, source_type, source_id, doc_id, content_hash,
                   embedding_model, embedding_dimension, schema_version, created_at, updated_at
            FROM ai_vector_document
            WHERE collection_name = #{collectionName}
            """)
    List<AiVectorDocumentDO> selectByCollection(@Param("collectionName") String collectionName);

    /**
     * 查询指定集合中某个来源类型的全部登记行。
     *
     * <p>用于清理诊断用的测试向量：只按来源类型读取测试文档，不加载真实菜单登记。
     * 来源类型与集合名都走 {@code #{...}} 参数绑定，调用方不得拼接字符串。</p>
     *
     * @param collectionName Milvus 集合名
     * @param sourceType     来源类型，当前只使用 {@code test_ingest}
     * @return 符合条件的登记行；无记录时为空列表
     */
    @Select("""
            SELECT id, collection_name, source_type, source_id, doc_id, content_hash,
                   embedding_model, embedding_dimension, schema_version, created_at, updated_at
            FROM ai_vector_document
            WHERE collection_name = #{collectionName}
              AND source_type = #{sourceType}
            """)
    List<AiVectorDocumentDO> selectByCollectionAndSourceType(
            @Param("collectionName") String collectionName,
            @Param("sourceType") String sourceType);

    /**
     * 按集合与 docId 批量删除登记行。
     *
     * <p>用于两类场景：重算前先让旧登记失效，确保新向量写入失败时下一轮不会被误判为
     * 已同步；以及删除已下架菜品前清理登记。调用方保证 {@code docIds} 非空。</p>
     *
     * @param collectionName Milvus 集合名
     * @param docIds         待删除的文档主键列表，非空
     * @return 实际删除的登记行数
     */
    @Delete("""
            <script>
            DELETE FROM ai_vector_document
            WHERE collection_name = #{collectionName}
              AND doc_id IN
              <foreach collection="docIds" item="docId" open="(" separator="," close=")">
                  #{docId}
              </foreach>
            </script>
            """)
    int deleteByDocIds(@Param("collectionName") String collectionName,
                       @Param("docIds") List<String> docIds);

    /**
     * 写入或更新一条向量登记。
     *
     * <p>唯一键为 (collection_name, doc_id)。重复写入（例如同步重试或并发保护失效）时
     * 更新内容哈希、模型、维度、结构版本与来源 ID，并刷新 updated_at；created_at 保留
     * 首次登记时间，便于观察该文档进入索引的周期。</p>
     *
     * @param row 待登记的向量文档行
     * @return 影响行数；插入为 1，命中唯一键更新且值有变化时为 2 或 1，未变化时为 0
     */
    @Insert("""
            INSERT INTO ai_vector_document
                (collection_name, source_type, source_id, doc_id, content_hash,
                 embedding_model, embedding_dimension, schema_version)
            VALUES (#{row.collectionName}, #{row.sourceType}, #{row.sourceId}, #{row.docId},
                    #{row.contentHash}, #{row.embeddingModel}, #{row.embeddingDimension},
                    #{row.schemaVersion})
            ON DUPLICATE KEY UPDATE
                source_type = VALUES(source_type),
                source_id = VALUES(source_id),
                content_hash = VALUES(content_hash),
                embedding_model = VALUES(embedding_model),
                embedding_dimension = VALUES(embedding_dimension),
                schema_version = VALUES(schema_version),
                updated_at = CURRENT_TIMESTAMP(3)
            """)
    int upsert(@Param("row") AiVectorDocumentDO row);
}
