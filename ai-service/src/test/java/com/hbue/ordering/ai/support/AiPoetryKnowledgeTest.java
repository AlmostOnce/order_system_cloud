package com.hbue.ordering.ai.support;

import com.hbue.ordering.ai.dto.AiKnowledgeSearchHit;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 古诗检索收敛规则单元测试。
 *
 * <p>固定三类过滤行为与同题反问条件：问题点名作者时只留该作者、有诗作时不带诗人小传、
 * 同篇最多两块；同题多作者且未点名作者时必须反问，点名作者后不得再反问。</p>
 *
 * @author order-system
 * @date 2026-12-22
 */
class AiPoetryKnowledgeTest {

    /** 李白的《将进酒》片段。 */
    private static final AiKnowledgeSearchHit LI_BAI = hit(11L, "《将进酒》 · 李白 · 古体", 0.92);

    /** 李贺的同题《将进酒》片段。 */
    private static final AiKnowledgeSearchHit LI_HE = hit(12L, "《将进酒》 · 李贺 · 古体", 0.90);

    /** 李白小传片段。 */
    private static final AiKnowledgeSearchHit LI_BAI_BIO = hit(13L, "作者 · 李白", 0.88);

    /**
     * 问题点名作者时只保留该作者的片段。
     */
    @Test
    void refineKeepsSpecifiedAuthor() {
        List<AiKnowledgeSearchHit> refined = AiPoetryKnowledge.refine(
                List.of(LI_BAI, LI_HE, LI_BAI_BIO), "背李白的将进酒");

        assertEquals(List.of(LI_BAI), refined);
    }

    /**
     * 召回到诗作时不再携带诗人小传。
     */
    @Test
    void refineDropsAuthorBioWhenPoemExists() {
        List<AiKnowledgeSearchHit> refined = AiPoetryKnowledge.refine(
                List.of(LI_BAI, LI_BAI_BIO), "将进酒写的是什么");

        assertFalse(refined.contains(LI_BAI_BIO));
        assertEquals(1, refined.size());
    }

    /**
     * 同一篇文档最多保留两块，长诗多块不会占满召回名额。
     */
    @Test
    void refineLimitsChunksPerDocument() {
        List<AiKnowledgeSearchHit> hits = List.of(
                hit(11L, "《长恨歌》 · 白居易 · 古体", 0.95),
                hit(11L, "《长恨歌》 · 白居易 · 古体", 0.93),
                hit(11L, "《长恨歌》 · 白居易 · 古体", 0.91));
        // 三块同属一篇文档，只保留前两块。
        assertEquals(2, AiPoetryKnowledge.refine(hits, "背长恨歌").size());
    }

    /**
     * 同题多作者且问题未点名作者时反问，文案列出双方供用户选择。
     */
    @Test
    void clarificationAsksWhenTitleHasTwoAuthors() {
        var question = AiPoetryKnowledge.clarificationQuestion(List.of(LI_BAI, LI_HE), "背诵将进酒");

        assertTrue(question.isPresent());
        assertTrue(question.get().contains("李白"));
        assertTrue(question.get().contains("李贺"));
    }

    /**
     * 问题已点名作者时不算歧义，不再反问。
     */
    @Test
    void clarificationSkippedWhenAuthorSpecified() {
        assertTrue(AiPoetryKnowledge.clarificationQuestion(
                List.of(LI_BAI, LI_HE), "背李白的将进酒").isEmpty());
    }

    /**
     * 构造一条检索片段。
     *
     * @param docId   知识文档编号
     * @param section 引用位置
     * @param score   相似度
     * @return 检索片段
     */
    private static AiKnowledgeSearchHit hit(long docId, String section, double score) {
        return new AiKnowledgeSearchHit(docId, "file-key-" + docId, "testv", "tang-poetry",
                section, 0, "诗句正文", "2026-12-22", score);
    }
}
