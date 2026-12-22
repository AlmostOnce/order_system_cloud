package com.hbue.ordering.ai.dto;

import java.time.LocalDateTime;

/**
 * 管理端知识文档视图。
 *
 * <p>只暴露台账字段，不包含原件正文；查看原件由前端凭 {@code fileKey} 带令牌调用
 * 文件服务的下载接口，避免经过 AI 服务中转大文件。{@code lastError} 只保存固定摘要，
 * 不会带出内网地址或异常堆栈。</p>
 *
 * @param id 文档编号
 * @param title 标题
 * @param category 分类编码
 * @param fileKey 原件键
 * @param fileName 原始文件名
 * @param fileExt 原件格式
 * @param fileSize 原件字节数
 * @param docVersion 影响检索的内容版本
 * @param enabled 是否参与检索
 * @param indexStatus 索引状态
 * @param indexProgress 当前索引进度百分比，仅索引中有效
 * @param chunkCount 已写入文本块数，成功后为最终块数
 * @param chunkTotal 本次索引解析出的块总数
 * @param indexSchemaVersion 最近成功索引的结构版本
 * @param embeddingModel 最近成功索引的向量模型
 * @param embeddingDimension 最近成功索引的向量维度
 * @param lastError 最近一次失败摘要
 * @param lastIndexedAt 最近成功索引时间
 * @param retryCount 连续失败次数
 * @param createdAt 创建时间
 * @param updatedAt 最近更新时间
 * @author order-system
 * @date 2026-12-21
 */
public record AiKnowledgeDocumentVO(
        Long id,
        String title,
        String category,
        String fileKey,
        String fileName,
        String fileExt,
        Long fileSize,
        Integer docVersion,
        boolean enabled,
        String indexStatus,
        Integer indexProgress,
        Integer chunkCount,
        Integer chunkTotal,
        String indexSchemaVersion,
        String embeddingModel,
        Integer embeddingDimension,
        String lastError,
        LocalDateTime lastIndexedAt,
        Integer retryCount,
        LocalDateTime createdAt,
        LocalDateTime updatedAt
) {
}
