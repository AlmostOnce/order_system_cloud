package com.hbue.ordering.search.support;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * RRF 融合单元测试。
 *
 * <p>覆盖单路保持原序、两路加权、重复候选不重复占名次、权重变化与同分稳定排序，
 * 保证分页不会因为并列名次而抖动。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
class RrfFusionTest {

    /**
     * 只有关键词路时，融合结果保持原有关键词顺序。
     */
    @Test
    void keepsKeywordOrderWhenOnlyKeywordPathPresent() {
        List<RrfFusion.Fused> fused = RrfFusion.fuse(
                List.of("1:10", "2:20", "3:30"), List.of(), 1.0, 1.0, 60);

        assertEquals(List.of("1:10", "2:20", "3:30"),
                fused.stream().map(RrfFusion.Fused::key).toList());
        assertEquals(1, fused.getFirst().keywordRank());
        assertEquals(0, fused.getFirst().vectorRank());
    }

    /**
     * 两路都命中的候选融合分更高，排在只被一路命中的候选之前。
     */
    @Test
    void putsItemFoundByBothPathsFirst() {
        List<RrfFusion.Fused> fused = RrfFusion.fuse(
                List.of("1:10", "2:20"), List.of("2:20", "3:30"), 1.0, 1.0, 60);

        assertEquals("2:20", fused.getFirst().key());
        // 该候选在关键词路排第 2、在向量路排第 1，两路都贡献分数。
        assertEquals(2, fused.getFirst().keywordRank());
        assertEquals(1, fused.getFirst().vectorRank());
        assertTrue(fused.getFirst().score() > fused.get(1).score());
    }

    /**
     * 同一候选在单路中重复出现时只保留首次名次，避免融合分被虚高。
     */
    @Test
    void keepsFirstRankForDuplicateCandidates() {
        List<RrfFusion.Fused> fused = RrfFusion.fuse(
                List.of("1:10", "1:10", "2:20"), List.of(), 1.0, 1.0, 60);

        assertEquals(2, fused.size());
        assertEquals(1, fused.getFirst().keywordRank());
        assertEquals(2, fused.get(1).keywordRank());
    }

    /**
     * 权重放大时，命中该路的候选排到前面。
     */
    @Test
    void appliesWeightsPerPath() {
        List<RrfFusion.Fused> fused = RrfFusion.fuse(
                List.of("1:10"), List.of("2:20"), 5.0, 1.0, 60);

        assertEquals("1:10", fused.getFirst().key());
        assertTrue(fused.getFirst().score() > fused.get(1).score());
    }

    /**
     * 同分时按关键词名次、向量名次与候选标识排序，保证分页稳定。
     *
     * <p>向量路首位与关键词路首位得分相同（都是 1/(k+1)），此时由关键词路名次决定先后：
     * 关键词路命中的候选排在只出现在向量路的候选之前。</p>
     */
    @Test
    void sortsTiesDeterministically() {
        List<RrfFusion.Fused> fused = RrfFusion.fuse(
                List.of("1:10", "2:20"), List.of("3:30"), 1.0, 1.0, 60);

        assertEquals(List.of("1:10", "3:30", "2:20"),
                fused.stream().map(RrfFusion.Fused::key).toList());
    }

    /**
     * 平滑常数必须为正数，非法值直接拒绝而不是静默产生错误排序。
     */
    @Test
    void rejectsNonPositiveSmoothingConstant() {
        assertThrows(IllegalArgumentException.class,
                () -> RrfFusion.fuse(List.of("1:10"), List.of(), 1.0, 1.0, 0));
    }
}
