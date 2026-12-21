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
 * <p>当前支持按集合读取全量登记、按集合与来源类型读取子集、按窗口读取子集，以及按 docId
 * 批量删除/写入；不支持按集合清空：同步流程必须逐批维护 Milvus 与登记表的一致性，
 * 不能出现登记已清空但向量残留。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
@Mapper
public interface AiVectorDocumentMapper extends BaseMapper<AiVectorDocumentDO> {

    /**
     * 查询某篇知识文档在指定集合中的块登记。集合与来源同时限定，
     * 避免清理知识文档时影响编号相同的菜品。
     * @param collectionName 知识集合名
     * @param sourceId 知识文档编号
     * @return 该文档的全部块登记
     */
    @Select("""
            SELECT * FROM ai_vector_document
            WHERE collection_name = #{collectionName}
              AND source_type = 'knowledge_chunk' AND source_id = #{sourceId}
            """)
    List<AiVectorDocumentDO> selectKnowledgeChunks(@Param("collectionName") String collectionName,
                                                   @Param("sourceId") Long sourceId);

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
            SELECT id, collection_name, source_type, source_id, window_id, doc_id, content_hash,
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
            SELECT id, collection_name, source_type, source_id, window_id, doc_id, content_hash,
                   embedding_model, embedding_dimension, schema_version, created_at, updated_at
            FROM ai_vector_document
            WHERE collection_name = #{collectionName}
              AND source_type = #{sourceType}
            """)
    List<AiVectorDocumentDO> selectByCollectionAndSourceType(
            @Param("collectionName") String collectionName,
            @Param("sourceType") String sourceType);

    /**
     * 查询指定集合中某个窗口下的全部菜单登记行。
     *
     * <p>窗口级增量同步的核心查询：用商品服务返回的窗口快照构造目标文档后，取该窗口
     * 已登记行做差量，才能发现「该窗口下已消失的菜品」并删除对应向量。窗口停用后商品
     * 服务不再返回该窗口快照，也只有这张登记表能回答它以前登记过哪些 docId。</p>
     *
     * <p>来源类型固定为菜单来源，避免把同一集合中的测试向量当成菜单文档误删；
     * 集合名、来源类型与窗口 ID 全部走 {@code #{...}} 参数绑定。</p>
     *
     * @param collectionName Milvus 集合名
     * @param sourceType     来源类型，窗口级同步传入 {@code menu_product}
     * @param windowId       档口 ID
     * @return 该窗口已登记的文档列表；无记录时为空列表
     */
    @Select("""
            SELECT id, collection_name, source_type, source_id, window_id, doc_id, content_hash,
                   embedding_model, embedding_dimension, schema_version, created_at, updated_at
            FROM ai_vector_document
            WHERE collection_name = #{collectionName}
              AND source_type = #{sourceType}
              AND window_id = #{windowId}
            """)
    List<AiVectorDocumentDO> selectByWindow(@Param("collectionName") String collectionName,
                                            @Param("sourceType") String sourceType,
                                            @Param("windowId") Long windowId);

    /**
     * 按集合与 docId 查询单条登记行。
     *
     * <p>供菜品级增量同步使用：事件只带一个 productId，需要先确认该文档是否登记过、
     * 以及登记时的窗口 ID 是否与事件窗口一致，才能决定「重建、删除还是改刷所属窗口」。
     * 相比读取全量登记再过滤，单行主键查询成本固定，不随菜品规模增长。</p>
     *
     * @param collectionName Milvus 集合名
     * @param docId          文档主键，形如 {@code menu:123}
     * @return 登记行；未登记时返回 null
     */
    @Select("""
            SELECT id, collection_name, source_type, source_id, window_id, doc_id, content_hash,
                   embedding_model, embedding_dimension, schema_version, created_at, updated_at
            FROM ai_vector_document
            WHERE collection_name = #{collectionName}
              AND doc_id = #{docId}
            """)
    AiVectorDocumentDO selectByDocId(@Param("collectionName") String collectionName,
                                     @Param("docId") String docId);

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
     * 更新内容哈希、模型、维度、结构版本、来源 ID 与窗口 ID，并刷新 updated_at；
     * created_at 保留首次登记时间，便于观察该文档进入索引的周期。窗口 ID 随每次写入
     * 一起更新，使菜品换窗口后登记行能自行纠正到新窗口，窗口级删除不会漏掉。</p>
     *
     * @param row 待登记的向量文档行
     * @return 影响行数；插入为 1，命中唯一键更新且值有变化时为 2 或 1，未变化时为 0
     */
    @Insert("""
            INSERT INTO ai_vector_document
                (collection_name, source_type, source_id, window_id, doc_id, content_hash,
                 embedding_model, embedding_dimension, schema_version)
            VALUES (#{row.collectionName}, #{row.sourceType}, #{row.sourceId}, #{row.windowId},
                    #{row.docId}, #{row.contentHash}, #{row.embeddingModel},
                    #{row.embeddingDimension}, #{row.schemaVersion})
            ON DUPLICATE KEY UPDATE
                source_type = VALUES(source_type),
                source_id = VALUES(source_id),
                window_id = VALUES(window_id),
                content_hash = VALUES(content_hash),
                embedding_model = VALUES(embedding_model),
                embedding_dimension = VALUES(embedding_dimension),
                schema_version = VALUES(schema_version),
                updated_at = CURRENT_TIMESTAMP(3)
            """)
    int upsert(@Param("row") AiVectorDocumentDO row);
}
