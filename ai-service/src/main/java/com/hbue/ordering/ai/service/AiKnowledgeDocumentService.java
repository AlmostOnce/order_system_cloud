package com.hbue.ordering.ai.service;

import com.hbue.ordering.ai.model.AiKnowledgeDocumentDO;

import java.util.List;

/**
 * 知识文档台账操作。调用方须先取得文件服务的原件元数据，再提交给台账。
 * 本服务不保存文件正文。
 */
public interface AiKnowledgeDocumentService {
    /**
     * 文件服务返回的原件信息。
     * @param fileKey 文件键
     * @param fileName 原始文件名
     * @param extension 扩展名
     * @param sha256 原件摘要
     * @param size 原件字节数
     */
    record Original(String fileKey, String fileName, String extension, String sha256, long size) {}

    /**
     * 台账分页结果。total 为符合条件的总数，不受本页 offset/limit 影响。
     * @param items 当前页文档
     * @param total 符合条件的总数
     */
    record Page(List<AiKnowledgeDocumentDO> items, long total) {}

    /**
     * 登记文档为待索引状态。
     * @param title 标题
     * @param category 分类
     * @param original 原件元数据
     * @param operator 操作人编号
     * @return 新建文档
     */
    AiKnowledgeDocumentDO create(String title, String category, Original original, long operator);

    /**
     * 修改标题、分类或替换原件，变更时递增版本并等待重建。
     * @param id 文档编号
     * @param version 调用方读取的版本，用于检测并发修改
     * @param title 新标题
     * @param category 新分类
     * @param original 新原件元数据
     * @param operator 操作人编号
     */
    void update(long id, int version, String title, String category, Original original, long operator);

    /**
     * 启用时等待重新索引，停用时清理向量。
     * @param id 文档编号
     * @param enabled 是否启用
     * @param operator 操作人编号
     */
    void setEnabled(long id, boolean enabled, long operator);

    /**
     * 逻辑删除并清理向量，原件仍由文件服务保存。
     * @param id 文档编号
     * @param operator 操作人编号
     */
    void delete(long id, long operator);

    /**
     * 按筛选条件分页读取台账，管理页使用；筛选值均可为空表示不限制。
     * @param keyword 标题或文件名关键字
     * @param category 分类编码
     * @param indexStatus 索引状态
     * @param enabled 启用状态，空表示全部
     * @param page 页码，从 1 开始
     * @param size 每页条数
     * @return 当前页与总数
     */
    Page page(String keyword, String category, String indexStatus, Boolean enabled, int page, int size);

    /**
     * 读取未删除的文档详情。
     * @param id 文档编号
     * @return 文档台账
     * @throws com.hbue.ordering.common.core.exception.BusinessException 文档不存在或已删除时抛出
     */
    AiKnowledgeDocumentDO requireActive(long id);
}
