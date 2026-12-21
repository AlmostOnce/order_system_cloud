package com.hbue.ordering.ai.support;

import com.hbue.ordering.ai.dto.AiKnowledgeSearchHit;
import org.junit.jupiter.api.Test;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 验证帮助中心片段编号与来源引用的顺序。 */
class AiKnowledgeReferencesTest {
    /** 同一章节多次命中时只显示一次来源。 */
    @Test
    void deduplicatesSourcesInRetrievalOrder() {
        var first = new AiKnowledgeSearchHit(1L, "file", "退款规则", "rule", "超时退款", 0, "第一段", "", 0.9);
        var second = new AiKnowledgeSearchHit(1L, "file", "退款规则", "rule", "超时退款", 1, "第二段", "", 0.8);
        assertTrue(AiKnowledgeReferences.context(List.of(first, second)).contains("[2] 退款规则"));
        assertEquals("\n\n参考来源：退款规则 · 超时退款", AiKnowledgeReferences.sources(List.of(first, second)));
        assertEquals("", AiKnowledgeReferences.sources(List.of()));
    }
}
