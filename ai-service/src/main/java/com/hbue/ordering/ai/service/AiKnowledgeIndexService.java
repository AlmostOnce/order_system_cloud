package com.hbue.ordering.ai.service;

import java.io.InputStream;

/**
 * 知识文档索引操作，调用方负责取得与文档版本对应的原件流。
 *
 * <p>{@link #SCHEMA_VERSION} 同时写入 Milvus metadata、{@code ai_vector_document}
 * 与 {@code ai_knowledge_document.index_schema_version}。切块规则、文本拼接方式或
 * metadata 结构发生不兼容变化时必须递增该值，定时对账据此自动重建旧文档；只改
 * 代码而不递增，会让新旧两种切块结果在同一集合里混用，检索结果不可复现。</p>
 */
public interface AiKnowledgeIndexService {

    /**
     * 当前知识索引结构版本。
     */
    String SCHEMA_VERSION = "kb_v1";

    /**
     * 解析原件并替换该文档的向量块。调用方关闭原件流。
     *
     * <p>实现会边读边计算原件摘要，并与台账中的 {@code file_sha256} 比对：文件服务里
     * 的原件被替换而台账未同步更新时，本次索引失败而不是把不一致的内容写进向量库。</p>
     *
     * @param documentId 知识文档编号
     * @param original 当前版本的原件流
     * @return 成功写入的块数
     */
    int rebuild(long documentId, InputStream original);

    /**
     * 清理指定文档的向量及登记，供停用和删除流程调用。
     * @param documentId 知识文档编号
     */
    void remove(long documentId);
}
