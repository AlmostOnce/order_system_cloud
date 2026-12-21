package com.hbue.ordering.ai.service;

import com.hbue.ordering.ai.dto.AiKnowledgeSearchHit;
import java.util.List;

/** 知识库语义检索，供规则问答与帮助中心复用。 */
public interface AiKnowledgeSearchService {
    /** 判断知识集合是否已启用，供对话工具决定是否装配。 */
    boolean isAvailable();

    /**
     * 查询当前启用且索引版本一致的知识片段。
     * @param query 查询内容
     * @param topK 最大返回条数，空值使用默认值
     * @param minSimilarity 最低相似度，空值使用默认值
     * @param category 分类编码，空值表示全部分类
     * @return 按相似度排列的来源片段
     */
    List<AiKnowledgeSearchHit> search(String query, Integer topK, Double minSimilarity, String category);
}
