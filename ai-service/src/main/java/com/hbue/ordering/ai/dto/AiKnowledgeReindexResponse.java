package com.hbue.ordering.ai.dto;

/**
 * 知识索引执行结果。
 *
 * <p>单个文档重建时 {@code attempted} 恒为 1；批量重建时按实际处理的文档数统计。
 * 失败数不为零不代表接口失败：每篇文档独立重建，失败原因写入各自台账的
 * {@code lastError}，调用方应提示管理员查看失败文档而不是整体重试。</p>
 *
 * @param attempted 本次处理的文档数
 * @param succeeded 重建成功的文档数
 * @param failed 重建失败的文档数
 * @param chunks 本次成功写入的向量块总数
 * @author order-system
 * @date 2026-12-21
 */
public record AiKnowledgeReindexResponse(int attempted, int succeeded, int failed, int chunks) {
}
