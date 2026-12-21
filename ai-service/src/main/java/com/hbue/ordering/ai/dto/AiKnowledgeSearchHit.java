package com.hbue.ordering.ai.dto;

/**
 * 知识检索命中及原件引用。片段仅用于规则说明，原件通过文件键查看。
 * @param kbDocId 知识文档编号
 * @param fileKey 原件键
 * @param title 文档标题
 * @param category 文档分类
 * @param section 章节路径或页码
 * @param chunkIndex 文档内块序号
 * @param snippet 命中的文本片段
 * @param updatedAt 向量写入时间
 * @param score 相似度
 */
public record AiKnowledgeSearchHit(Long kbDocId, String fileKey, String title, String category,
                                   String section, Integer chunkIndex, String snippet,
                                   String updatedAt, Double score) {
}
