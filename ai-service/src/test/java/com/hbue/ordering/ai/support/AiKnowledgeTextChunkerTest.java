package com.hbue.ordering.ai.support;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 验证知识文本切块的章节引用、码点长度、重叠与容量边界。 */
class AiKnowledgeTextChunkerTest {
    /** Markdown 切换同级标题后，旧的下级标题不能残留在引用路径中。 */
    @Test
    void preservesHeadingPaths() {
        var chunker = new AiKnowledgeTextChunker(100, 10, 1, 20);
        var chunks = chunker.markdown("# 退款规则\n总则\n## 超时退款\n超时说明\n## 手动退款\n申请说明");
        assertEquals(3, chunks.size());
        assertEquals("退款规则", chunks.get(0).section());
        assertEquals("退款规则 > 超时退款", chunks.get(1).section());
        assertEquals("退款规则 > 手动退款", chunks.get(2).section());
        assertEquals(2, chunks.get(2).index());
    }

    /** 码点切分不能拆开代理对，相邻块应保留配置的重叠内容。 */
    @Test
    void splitsByCodePointWithOverlap() {
        var chunker = new AiKnowledgeTextChunker(4, 1, 1, 10);
        var chunks = chunker.plainText("甲乙🍚丙丁戊");
        assertEquals(2, chunks.size());
        assertEquals("甲乙🍚丙", chunks.get(0).text());
        assertEquals("丙丁戊", chunks.get(1).text());
        assertTrue(chunks.get(0).text().codePointCount(0, chunks.get(0).text().length()) <= 4);
    }

    /** PDF 页码等位置由调用方提供，切分后仍绑定原页面。 */
    @Test
    void preservesPageReferencesAndSkipsBlankSections() {
        var chunker = new AiKnowledgeTextChunker(20, 2, 2, 10);
        var chunks = chunker.sections(List.of(new AiKnowledgeTextChunker.Section("第 1 页", "  "),
                new AiKnowledgeTextChunker.Section("第 2 页", "有效内容")));
        assertEquals(1, chunks.size());
        assertEquals("第 2 页", chunks.getFirst().section());
        assertEquals(0, chunks.getFirst().index());
    }

    /** 超限时报告失败，避免调用方把不完整文档标记为索引成功。 */
    @Test
    void rejectsInvalidSettingsAndExcessChunks() {
        assertThrows(IllegalArgumentException.class, () -> new AiKnowledgeTextChunker(4, 4, 1, 1));
        var chunker = new AiKnowledgeTextChunker(4, 1, 1, 1);
        assertThrows(IllegalArgumentException.class, () -> chunker.plainText("甲乙丙丁戊"));
    }
}
