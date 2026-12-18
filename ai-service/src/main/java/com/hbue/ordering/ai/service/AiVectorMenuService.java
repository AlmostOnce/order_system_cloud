package com.hbue.ordering.ai.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.hbue.ordering.ai.model.AiVectorDocumentDO;
import com.hbue.ordering.ai.dto.AiVectorSearchRequest;
import com.hbue.ordering.ai.dto.AiVectorSearchResponse;
import com.hbue.ordering.ai.dto.AiVectorSyncResponse;
import com.hbue.ordering.ai.dto.AiVectorTestCleanupResponse;
import com.hbue.ordering.ai.dto.AiVectorTestIngestRequest;
import com.hbue.ordering.ai.dto.AiVectorTestIngestResponse;
import com.hbue.ordering.ai.dto.AiVectorTestSearchRequest;
import com.hbue.ordering.ai.dto.AiVectorTestSearchResponse;

import java.util.Optional;

/**
 * 菜单菜品向量入库与语义检索服务。
 *
 * <p>本服务是 Milvus 集合 {@code ai_menu_vectors_v2} 的唯一写入入口（符合 ADR-0001
 * 的“ai-service 统一负责写入”约束），也对外提供基于该集合的菜品语义检索。商品事实
 * 通过 {@code ProductSearchSourceClient} 的只读内部接口获取，不直接跨库查询商品表。</p>
 *
 * <p>入库与检索都按“AI 是增强层”设计：依赖不可用时返回明确的 AI 业务错误码，不
 * 伪造成功结果；检索结果只是候选，调用方需要实时价格或可售状态时仍应回查商品服务。</p>
 *
 * <p>接口继承 {@link IService} 复用 MyBatis-Plus 的基础单表能力；业务规则仍由下列领域方法保证，
 * 调用方不要用通用 CRUD 绕过状态与权限判断。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
public interface AiVectorMenuService extends IService<AiVectorDocumentDO> {

    /**
     * 手动触发一次菜单向量差量同步；同一时刻已有同步在执行时抛出冲突业务异常。
     *
     * @param force true 表示忽略登记表中的哈希与模型配置，对所有有效菜品强制重建向量；
     *              false 表示只处理新增、内容变化、模型/维度/结构版本变化或已下架的文档
     * @return 本次同步结果摘要
     */
    AiVectorSyncResponse syncMenuVectors(boolean force);

    /**
     * 定时任务使用的向量同步入口：抢不到分布式同步租约时返回空，不抛冲突异常。
     *
     * <p>启动补偿和定时对账在多实例部署时每个实例都会触发，未抢到租约的实例应安静
     * 跳过本轮，由持锁实例完成同步；下一轮调度自然重试。</p>
     *
     * @param force 是否强制全量重建
     * @return 本次同步结果；未抢到租约或 Redis 不可用时为空
     */
    Optional<AiVectorSyncResponse> syncMenuVectorsIfIdle(boolean force);

    /**
     * 写入一条独立的测试文档，用于验证 embedding 与 Milvus 链路是否连通。
     *
     * <p>文档使用来源类型 {@code test_ingest} 与独立测试主键，不会出现在菜单语义
     * 检索中；下一次菜单向量同步会将其当作过期登记自动清理。每次调用生成新的主键，
     * 重复调用不会覆盖已有文档或真实菜品向量。</p>
     *
     * @param request 测试文本与可选标题
     * @return 本次写入的文档主键、模型、集合与耗时摘要
     */
    AiVectorTestIngestResponse ingestTestDocument(AiVectorTestIngestRequest request);

    /**
     * 检索测试入库写入的文档，用于验证写入后能否被语义检索命中。
     *
     * <p>过滤表达式固定限定 {@code sourceType == test_ingest}，不会返回真实菜单菜品
     * 向量；只读诊断接口，不修改任何向量或登记数据。</p>
     *
     * @param request 查询词、topK 与相似度阈值
     * @return 按相似度降序排列的测试文档命中
     */
    AiVectorTestSearchResponse searchTestVectors(AiVectorTestSearchRequest request);

    /**
     * 显式清理测试入库写入的向量文档。
     *
     * <p>只删除来源类型为 {@code test_ingest} 的文档及其登记行，不触碰真实菜单向量；
     * 删除顺序为先删 Milvus 向量、再删登记行，避免丢失主键后无法定位残留向量。提供
     * 该入口是为了让管理端在诊断结束后可以立即清理测试数据，而不是只能等下一次菜单
     * 同步顺带清理。</p>
     *
     * @return 实际删除的测试文档数量与耗时
     */
    AiVectorTestCleanupResponse cleanupTestDocuments();

    /**
     * 按自然语言或关键词检索菜单菜品向量。
     *
     * @param request 查询词、topK、相似度阈值与可选窗口/餐厅/分类过滤条件
     * @return 按相似度降序排列的菜品候选
     */
    AiVectorSearchResponse searchMenu(AiVectorSearchRequest request);

    /**
     * 判断当前上下文是否装配了 VectorStore（即 Milvus 通路已启用）。
     *
     * <p>调度任务在定时触发时先检查该值，未启用向量库时直接跳过而不是每次打印异常；
     * 单轮对话链路在 {@code AI_VECTORSTORE_TYPE=none} 时仍可正常工作。</p>
     *
     * @return true 表示 VectorStore 可用；false 表示向量库通路未装配
     */
    boolean isVectorStoreAvailable();
}
