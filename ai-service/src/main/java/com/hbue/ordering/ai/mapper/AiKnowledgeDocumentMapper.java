package com.hbue.ordering.ai.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hbue.ordering.ai.model.AiKnowledgeDocumentDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** 知识文档台账访问，索引扫描只读取启用且未删除的文档。 */
@Mapper
public interface AiKnowledgeDocumentMapper extends BaseMapper<AiKnowledgeDocumentDO> {
    /**
     * 按编号读取可参与索引的待处理或失败文档。
     * @param maxRetries 失败自动重试次数上限
     * @param limit 本次扫描最多返回的条数
     * @return 按编号排序的待处理文档
     */
    @Select("""
            SELECT * FROM ai_knowledge_document
            WHERE is_deleted = 0 AND enabled = 1
              AND (index_status = 'PENDING'
                   OR (index_status = 'FAILED' AND retry_count < #{maxRetries}))
            ORDER BY id
            LIMIT #{limit}
            """)
    List<AiKnowledgeDocumentDO> selectPending(@Param("maxRetries") int maxRetries, @Param("limit") int limit);

    /**
     * 读取未逻辑删除的文档，调用方进一步判断启用状态。
     * @param id 文档编号
     * @return 文档记录，不存在时为空
     */
    @Select("SELECT * FROM ai_knowledge_document WHERE id = #{id} AND is_deleted = 0")
    AiKnowledgeDocumentDO selectActiveRecord(@Param("id") Long id);

    /**
     * 按筛选条件分页读取知识文档台账。
     *
     * <p>所有筛选值都通过 {@code #{...}} 绑定；只有「字段是否存在」这类结构判断用
     * {@code <if>}，不把用户输入拼接进 SQL。按主键倒序返回，管理页默认先看到最近
     * 登记的文档。</p>
     *
     * @param keyword 标题或文件名关键字，可为空
     * @param category 分类编码，可为空
     * @param indexStatus 索引状态，可为空
     * @param enabled 启用状态，可为空
     * @param offset 跳过条数
     * @param limit 本次最多返回条数
     * @return 当前页文档
     */
    @Select("""
            <script>
            SELECT * FROM ai_knowledge_document
            WHERE is_deleted = 0
            <if test="keyword != null and keyword != ''">
              AND (title LIKE CONCAT('%', #{keyword}, '%') OR file_name LIKE CONCAT('%', #{keyword}, '%'))
            </if>
            <if test="category != null and category != ''">
              AND category = #{category}
            </if>
            <if test="indexStatus != null and indexStatus != ''">
              AND index_status = #{indexStatus}
            </if>
            <if test="enabled != null">
              AND enabled = #{enabled}
            </if>
            ORDER BY id DESC
            LIMIT #{limit} OFFSET #{offset}
            </script>
            """)
    List<AiKnowledgeDocumentDO> selectPage(@Param("keyword") String keyword,
                                           @Param("category") String category,
                                           @Param("indexStatus") String indexStatus,
                                           @Param("enabled") Integer enabled,
                                           @Param("offset") int offset,
                                           @Param("limit") int limit);

    /**
     * 统计符合管理页筛选条件的文档总数，条件与 {@link #selectPage} 保持一致。
     * @param keyword 标题或文件名关键字，可为空
     * @param category 分类编码，可为空
     * @param indexStatus 索引状态，可为空
     * @param enabled 启用状态，可为空
     * @return 文档总数
     */
    @Select("""
            <script>
            SELECT COUNT(*) FROM ai_knowledge_document
            WHERE is_deleted = 0
            <if test="keyword != null and keyword != ''">
              AND (title LIKE CONCAT('%', #{keyword}, '%') OR file_name LIKE CONCAT('%', #{keyword}, '%'))
            </if>
            <if test="category != null and category != ''">
              AND category = #{category}
            </if>
            <if test="indexStatus != null and indexStatus != ''">
              AND index_status = #{indexStatus}
            </if>
            <if test="enabled != null">
              AND enabled = #{enabled}
            </if>
            </script>
            """)
    long countPage(@Param("keyword") String keyword,
                   @Param("category") String category,
                   @Param("indexStatus") String indexStatus,
                   @Param("enabled") Integer enabled);

    /**
     * 读取全部启用且未删除的文档，供强制全量重建使用。
     *
     * <p>知识文档规模是几十到几百篇，一次性读出后逐篇重建比按游标轮询更简单；单次
     * 处理数量由调用方按批次限制，避免一次请求长时间占用线程。</p>
     *
     * @param limit 本次最多返回条数
     * @return 按编号升序排列的启用文档
     */
    @Select("""
            SELECT * FROM ai_knowledge_document
            WHERE is_deleted = 0 AND enabled = 1
            ORDER BY id
            LIMIT #{limit}
            """)
    List<AiKnowledgeDocumentDO> selectEnabled(@Param("limit") int limit);

    /**
     * 读取索引结构或向量模型已变化的文档，供定时对账自动重建。
     *
     * <p>比较的是「最近一次成功索引时记录的值」：空值同样视为过期，因为早期数据或
     * 手工补录的台账可能没有这些字段。任务只返回状态为 READY 的文档，处理中或已失败
     * 的文档由待处理扫描负责，避免同一篇文档被两条查询重复选中。</p>
     *
     * <p>该注解 SQL 没有 {@code <script>} 标签，MyBatis 不会按 XML 解析，因此比较符
     * 必须直接写 {@code <>}。写成 {@code &lt;&gt;} 会原样发给 MySQL，触发
     * BadSqlGrammarException。</p>
     *
     * @param schemaVersion 当前切分结构版本
     * @param embeddingModel 当前向量模型名
     * @param embeddingDimension 当前向量维度
     * @param limit 本次最多返回条数
     * @return 需要重建的文档
     */
    @Select("""
            SELECT * FROM ai_knowledge_document
            WHERE is_deleted = 0 AND enabled = 1 AND index_status = 'READY'
              AND (index_schema_version IS NULL OR index_schema_version <> #{schemaVersion}
                   OR embedding_model IS NULL OR embedding_model <> #{embeddingModel}
                   OR embedding_dimension IS NULL OR embedding_dimension <> #{embeddingDimension})
            ORDER BY id
            LIMIT #{limit}
            """)
    List<AiKnowledgeDocumentDO> selectStale(@Param("schemaVersion") String schemaVersion,
                                            @Param("embeddingModel") String embeddingModel,
                                            @Param("embeddingDimension") int embeddingDimension,
                                            @Param("limit") int limit);
}
