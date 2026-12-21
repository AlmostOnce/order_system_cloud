package com.hbue.ordering.ai.support;

import com.hbue.ordering.ai.dto.AiMenuCard;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 验证单轮卡片去重、定位校验和容量限制。 */
class AiReplyCardsTest {
    /** 构造仅含定位字段的候选，便于独立验证收集规则。 */
    private AiMenuCard card(Long product, Long window) {
        return new AiMenuCard(product, window, null, "菜品", "", "", null, "", "");
    }

    @Test
    void ignoresInvalidAndDuplicateCandidatesAndCapsAtFive() {
        AiReplyCards cards = new AiReplyCards();
        cards.add(null);
        cards.add(card(null, 1L));
        cards.add(card(1L, 0L));
        cards.add(card(1L, 1L));
        cards.add(card(1L, 1L));
        for (long id = 2; id <= 6; id++) {
            cards.add(card(id, 1L));
        }
        assertEquals(5, cards.snapshot().size());
        assertEquals(1L, cards.snapshot().getFirst().productId());
        // 快照不可修改，避免响应组装时改变工具收集状态。
        assertThrows(UnsupportedOperationException.class, () -> cards.snapshot().clear());
    }
}
