package com.hbue.ordering.search.support;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reciprocal Rank Fusion（RRF）融合算法。
 *
 * <p>RRF 只依赖各路的名次而不依赖分数，天然适合把 ES 相关性分与向量相似度分放在同一
 * 尺度上比较：两路分数不可比，直接加权求和会被其中一路的量纲主导。</p>
 *
 * <p>融合分公式：{@code score(item) = Σ_path(weight_path / (k + rank_path(item)))}，
 * 名次从 1 开始；只出现在一路的条目同样参与计算，缺失的一路不贡献分数。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
public final class RrfFusion {

    /**
     * 工具类不允许实例化。
     */
    private RrfFusion() {
    }

    /**
     * 融合后的候选。
     *
     * @param key        候选标识，格式为 {@code windowId:productId}
     * @param score      融合分
     * @param keywordRank 关键词路名次；未出现时为 0
     * @param vectorRank 向量路名次；未出现时为 0
     */
    public record Fused(String key, double score, int keywordRank, int vectorRank) {
    }

    /**
     * 按 RRF 融合两路有序候选。
     *
     * <p>排序规则：融合分降序 → 关键词路名次升序（关键词命中的结果优先）→ 向量路名次
     * 升序 → 候选标识字典序。最后一级保证同一批候选的顺序稳定，分页不会因为并列而抖动。</p>
     *
     * @param keywordOrder  关键词路有序候选，可为空
     * @param vectorOrder   向量路有序候选，可为空
     * @param keywordWeight 关键词路权重
     * @param vectorWeight  向量路权重
     * @param k             平滑常数，必须为正
     * @return 按融合分降序排列的候选列表
     */
    public static List<Fused> fuse(List<String> keywordOrder, List<String> vectorOrder,
                                   double keywordWeight, double vectorWeight, int k) {
        if (k <= 0) {
            throw new IllegalArgumentException("RRF 平滑常数必须为正数");
        }
        Map<String, Integer> keywordRanks = rank(keywordOrder);
        Map<String, Integer> vectorRanks = rank(vectorOrder);

        Set<String> keys = new LinkedHashSet<>(keywordRanks.keySet());
        keys.addAll(vectorRanks.keySet());

        List<Fused> fused = new ArrayList<>(keys.size());
        for (String key : keys) {
            Integer keywordRank = keywordRanks.get(key);
            Integer vectorRank = vectorRanks.get(key);
            double score = 0.0;
            if (keywordRank != null) {
                score += keywordWeight / (k + keywordRank);
            }
            if (vectorRank != null) {
                score += vectorWeight / (k + vectorRank);
            }
            fused.add(new Fused(key, score,
                    keywordRank == null ? 0 : keywordRank,
                    vectorRank == null ? 0 : vectorRank));
        }
        fused.sort((left, right) -> {
            int byScore = Double.compare(right.score(), left.score());
            if (byScore != 0) {
                return byScore;
            }
            int byKeywordRank = compareRank(left.keywordRank(), right.keywordRank());
            if (byKeywordRank != 0) {
                return byKeywordRank;
            }
            int byVectorRank = compareRank(left.vectorRank(), right.vectorRank());
            if (byVectorRank != 0) {
                return byVectorRank;
            }
            return left.key().compareTo(right.key());
        });
        return List.copyOf(fused);
    }

    /**
     * 把有序候选列表转换为名次表。
     *
     * <p>重复候选只保留首次出现的位置：同一道菜在结果里出现两次不应占用两个名次，
     * 否则它的融合分会被虚高。</p>
     *
     * @param order 有序候选列表，可为空
     * @return 名次表，名次从 1 开始
     */
    private static Map<String, Integer> rank(List<String> order) {
        Map<String, Integer> ranks = new HashMap<>();
        if (order == null || order.isEmpty()) {
            return ranks;
        }
        int position = 1;
        for (String key : order) {
            if (key == null || key.isBlank()) {
                continue;
            }
            // 重复候选不占用新的名次：它的真实位置仍是首次出现的位置，
            // 否则同一道菜重复出现会让它后面的候选名次整体后移，融合分被压低。
            if (ranks.putIfAbsent(key, position) == null) {
                position++;
            }
        }
        return ranks;
    }

    /**
     * 比较两路名次：未出现的候选（名次 0）排在最后。
     *
     * @param left  左侧名次
     * @param right 右侧名次
     * @return 小于 0 表示左侧应排在前面
     */
    private static int compareRank(int left, int right) {
        int leftValue = left == 0 ? Integer.MAX_VALUE : left;
        int rightValue = right == 0 ? Integer.MAX_VALUE : right;
        return Integer.compare(leftValue, rightValue);
    }
}
