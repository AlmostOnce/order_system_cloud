package com.hbue.ordering.ai.service;

import com.hbue.ordering.ai.dto.AiKnowledgeCategoryVO;
import com.hbue.ordering.ai.dto.AiKnowledgeDocumentCreateRequest;
import com.hbue.ordering.ai.dto.AiKnowledgeDocumentPageVO;
import com.hbue.ordering.ai.dto.AiKnowledgeDocumentUpdateRequest;
import com.hbue.ordering.ai.dto.AiKnowledgeDocumentVO;
import com.hbue.ordering.ai.dto.AiKnowledgeReindexResponse;
import com.hbue.ordering.ai.dto.AiKnowledgeSearchRequest;
import com.hbue.ordering.ai.dto.AiKnowledgeSearchResponse;

import java.util.List;

/**
 * 管理端知识库操作与检索入口。
 *
 * <p>本服务只做编排：登记/修改时向文件服务回查原件归属与类型组，索引交给
 * {@link AiKnowledgeSyncService}，检索交给 {@link AiKnowledgeSearchService}。权限与
 * 审计在控制器层统一声明，服务层不读取当前登录上下文，操作人编号由调用方显式传入，
 * 便于定时任务与测试复用同一实现。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
public interface AiKnowledgeAdminService {

    /**
     * 分页查询知识文档台账。
     *
     * @param keyword 标题或文件名关键字，可为空
     * @param category 分类编码，可为空
     * @param indexStatus 索引状态，可为空
     * @param enabled 启用状态，可为空
     * @param page 页码，从 1 开始
     * @param size 每页条数
     * @return 当前页与总数
     */
    AiKnowledgeDocumentPageVO page(String keyword, String category, String indexStatus,
                                   Boolean enabled, int page, int size);

    /**
     * 查询允许的知识分类白名单及展示名称。
     *
     * <p>管理端下拉选项必须与服务端校验同源，避免前端能选、后端拒收。
     * 列表由配置 {@code ai.knowledge.categories} 提供，名称由
     * {@code ai.knowledge.category-labels} 提供；改配置即可扩展分类。</p>
     *
     * @return 分类编码与中文名称，顺序与配置一致
     */
    List<AiKnowledgeCategoryVO> categories();

    /**
     * 查询文档详情。
     *
     * @param id 文档编号
     * @return 文档视图
     */
    AiKnowledgeDocumentVO detail(long id);

    /**
     * 登记知识文档，原始信息取自文件服务。
     *
     * @param request 标题、分类与文件键
     * @param operator 操作人编号
     * @return 新建的文档视图
     */
    AiKnowledgeDocumentVO create(AiKnowledgeDocumentCreateRequest request, long operator);

    /**
     * 修改标题、分类或替换原件，并发冲突时返回 409。
     *
     * @param id 文档编号
     * @param request 版本号与新的台账字段
     * @param operator 操作人编号
     * @return 更新后的文档视图
     */
    AiKnowledgeDocumentVO update(long id, AiKnowledgeDocumentUpdateRequest request, long operator);

    /**
     * 启用或停用文档。
     *
     * @param id 文档编号
     * @param enabled true 启用并等待重建，false 停用并清理向量
     * @param operator 操作人编号
     * @return 更新后的文档视图
     */
    AiKnowledgeDocumentVO updateEnabled(long id, boolean enabled, long operator);

    /**
     * 逻辑删除文档，可选同时删除文件服务中的原件。
     *
     * @param id 文档编号
     * @param deleteFile 是否删除原件
     * @param operator 操作人编号
     */
    void delete(long id, boolean deleteFile, long operator);

    /**
     * 手动重建单篇文档。
     *
     * @param id 文档编号
     * @return 本次重建结果
     */
    AiKnowledgeReindexResponse reindex(long id);

    /**
     * 手动触发批量重建。
     *
     * @param force false 只处理待处理、失败未超限与模型/结构过期的文档；true 重建全部启用文档
     * @return 本次重建结果
     */
    AiKnowledgeReindexResponse reindexAll(boolean force);

    /**
     * 知识库检索，供管理端联调与对话工具共用。
     *
     * @param request 查询词、条数与过滤条件
     * @return 命中片段
     */
    AiKnowledgeSearchResponse search(AiKnowledgeSearchRequest request);
}
