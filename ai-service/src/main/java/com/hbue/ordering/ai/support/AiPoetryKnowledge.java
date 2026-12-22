package com.hbue.ordering.ai.support;

import com.hbue.ordering.ai.dto.AiKnowledgeSearchHit;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 古诗场景的知识片段收敛规则。
 *
 * <p>语义检索只按相似度排序，不认作者也不认诗题：问「背李白的将进酒」时，李贺的同题
 * 《将进酒》、别的李白的诗以及诗人小传会一起进入上下文。小模型看到多个版本后容易
 * 串作者、凭记忆补字，所以检索结果在交给模型之前要先按三条规则收敛：</p>
 *
 * <ol>
 *   <li><b>作者一致</b>：问题里出现了候选片段中的作者名时，只保留该作者的片段；</li>
 *   <li><b>诗作优先</b>：只要召回到诗作，就不再携带诗人小传，避免传记挤占诗作上下文；</li>
 *   <li><b>同篇限块</b>：同一篇文档最多保留两块，长诗多块不会占满全部召回名额。</li>
 * </ol>
 *
 * <p>作者与诗题都从片段的引用位置（{@code section}）解析，格式由
 * {@link AiKnowledgeDocumentParser} 固定：诗作为「《诗题》 · 作者 · 体裁」，
 * 诗人小传为「作者 · 姓名」。解析不到作者或诗题的片段（例如普通文档）不参与作者
 * 过滤与同题判定，按原样保留。</p>
 *
 * <p>当同一诗题存在多个作者、而问题没有指明作者时，这里直接给出反问文案，由调用方
 * 按固定答复返回，不调用模型——让模型在两个版本之间自行挑一个，正是串作者的来源。</p>
 *
 * @author order-system
 * @date 2026-12-22
 */
public final class AiPoetryKnowledge {

    /**
     * 诗人小传片段引用位置的前缀，与解析器生成格式一致。
     */
    private static final String AUTHOR_BIO_PREFIX = "作者 · ";

    /**
     * 单篇文档最多保留的块数：长诗切块后同篇可能命中多块，两段足以覆盖正文开头与展开部分。
     */
    private static final int MAX_CHUNKS_PER_DOCUMENT = 2;

    private AiPoetryKnowledge() {
    }

    /**
     * 收敛检索结果：作者一致 → 诗作优先 → 同篇限块。
     *
     * <p>输入应已按相似度倒序，本方法只做过滤，不重排，保证靠前的片段仍是对问题最相关的。
     * 过滤后可能为空（例如问题点名的作者没有任何命中），调用方按「无参考片段」处理。</p>
     *
     * @param hits  已按相似度排序的检索片段
     * @param query 用户问题原文，用于识别指定的作者
     * @return 不可变片段列表，可能为空
     */
    public static List<AiKnowledgeSearchHit> refine(List<AiKnowledgeSearchHit> hits, String query) {
        if (hits == null || hits.isEmpty()) {
            return List.of();
        }
        String question = query == null ? "" : query;

        // 1. 作者一致：问题点名了某个作者时，其他作者的同题片段、他人小传全部丢弃。
        List<AiKnowledgeSearchHit> authorMatched = new ArrayList<>();
        for (AiKnowledgeSearchHit hit : hits) {
            String author = authorOf(hit);
            if (!author.isEmpty() && question.contains(author)) {
                authorMatched.add(hit);
            }
        }
        List<AiKnowledgeSearchHit> byAuthor = authorMatched.isEmpty() ? hits : authorMatched;

        // 2. 诗作优先：只要召回到诗作，就不再使用诗人小传，避免传记片段参与正文生成。
        boolean hasPoem = byAuthor.stream().anyMatch(hit -> titleOf(hit) != null);
        List<AiKnowledgeSearchHit> poemFirst = new ArrayList<>();
        for (AiKnowledgeSearchHit hit : byAuthor) {
            if (!hasPoem || titleOf(hit) != null) {
                poemFirst.add(hit);
            }
        }

        // 3. 同篇限块：按文档编号计数，超出上限的块直接丢弃，不留给模型自行取舍。
        Map<Long, Integer> perDocument = new HashMap<>();
        List<AiKnowledgeSearchHit> limited = new ArrayList<>();
        for (AiKnowledgeSearchHit hit : poemFirst) {
            int used = perDocument.merge(hit.kbDocId(), 1, Integer::sum);
            if (used <= MAX_CHUNKS_PER_DOCUMENT) {
                limited.add(hit);
            }
        }
        return List.copyOf(limited);
    }

    /**
     * 同题多作者时生成反问文案。
     *
     * <p>只在问题没有指明作者时触发；同一诗题下出现两个及以上作者即视为歧义。
     * 只取第一个歧义诗题反问，避免一次抛出多个问题把用户绕住。</p>
     *
     * @param hits  已收敛的检索片段
     * @param query 用户问题原文
     * @return 反问文案；没有歧义时返回空
     */
    public static Optional<String> clarificationQuestion(List<AiKnowledgeSearchHit> hits, String query) {
        if (hits == null || hits.isEmpty()) {
            return Optional.empty();
        }
        String question = query == null ? "" : query;
        Map<String, LinkedHashSet<String>> authorsByTitle = new LinkedHashMap<>();
        for (AiKnowledgeSearchHit hit : hits) {
            String title = titleOf(hit);
            String author = authorOf(hit);
            if (title == null || author.isEmpty()) {
                continue;
            }
            authorsByTitle.computeIfAbsent(title, key -> new LinkedHashSet<>()).add(author);
        }
        for (Map.Entry<String, LinkedHashSet<String>> entry : authorsByTitle.entrySet()) {
            if (entry.getValue().size() < 2) {
                continue;
            }
            // 问题已经点名其中一位作者时不算歧义，作者过滤已在 refine 阶段完成。
            boolean specified = entry.getValue().stream().anyMatch(question::contains);
            if (specified) {
                continue;
            }
            return Optional.of("《" + entry.getKey() + "》有 " + String.join("、", entry.getValue())
                    + " " + countLabel(entry.getValue().size()) + "版本，请告诉我想看哪一位的？");
        }
        return Optional.empty();
    }

    /**
     * 从片段引用位置解析诗题。
     *
     * @param hit 检索片段
     * @return 诗题；作者小传或非诗作片段返回 {@code null}
     */
    static String titleOf(AiKnowledgeSearchHit hit) {
        String section = sectionOf(hit);
        if (!section.startsWith("《")) {
            return null;
        }
        int end = section.indexOf('》');
        if (end <= 1) {
            return null;
        }
        return section.substring(1, end).strip();
    }

    /**
     * 从片段引用位置解析作者。
     *
     * @param hit 检索片段
     * @return 作者名；解析不到时返回空串
     */
    static String authorOf(AiKnowledgeSearchHit hit) {
        String section = sectionOf(hit);
        if (section.startsWith(AUTHOR_BIO_PREFIX)) {
            return section.substring(AUTHOR_BIO_PREFIX.length()).strip();
        }
        if (!section.startsWith("《")) {
            return "";
        }
        int end = section.indexOf('》');
        if (end < 0) {
            return "";
        }
        // 「》」之后是「 · 作者 · 体裁」，作者是第一个分隔符之前的部分。
        String rest = section.substring(end + 1).strip();
        if (rest.startsWith("·")) {
            rest = rest.substring(1).strip();
        }
        int separator = rest.indexOf(" · ");
        return (separator < 0 ? rest : rest.substring(0, separator)).strip();
    }

    /**
     * 取去空白后的引用位置，空值按空串处理。
     *
     * @param hit 检索片段
     * @return 引用位置
     */
    private static String sectionOf(AiKnowledgeSearchHit hit) {
        return hit.section() == null ? "" : hit.section().strip();
    }

    /**
     * 版本数量的中文表述。
     *
     * @param size 作者数量
     * @return 「两」「三」或「多」
     */
    private static String countLabel(int size) {
        return switch (size) {
            case 2 -> "两个";
            case 3 -> "三个";
            default -> "多个";
        };
    }
}
