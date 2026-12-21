package com.hbue.ordering.ai.support;

import com.hbue.ordering.ai.dto.AiMenuCard;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 单轮对话的菜品候选收集器。实例随工具绑定创建，避免不同用户的候选混用。
 * 工具可能并发执行，因此写入与快照使用同一把锁。
 */
public final class AiReplyCards {
    /** 与菜单工具的返回上限一致，限制多次调用后的展示数量。 */
    private static final int MAX_CARDS = 5;
    /** 按首次命中顺序保存，供回答结束后回查。 */
    private final List<AiMenuCard> cards = new ArrayList<>(MAX_CARDS);
    /** 档口与菜品组合用于跨工具调用去重。 */
    private final Set<String> seen = new HashSet<>();

    /**
     * 收集有效候选。定位字段缺失、重复或已满时忽略。
     * @param card 工具命中投影，允许为空
     */
    public synchronized void add(AiMenuCard card) {
        if (card == null || cards.size() >= MAX_CARDS || card.productId() == null
                || card.productId() <= 0 || card.windowId() == null || card.windowId() <= 0) {
            return;
        }
        if (seen.add(card.windowId() + ":" + card.productId())) {
            cards.add(card);
        }
    }

    /** 返回不可变快照，避免调用方修改收集状态。 */
    public synchronized List<AiMenuCard> snapshot() {
        return List.copyOf(cards);
    }

    /** 判断本轮是否收集到候选。 */
    public synchronized boolean isEmpty() {
        return cards.isEmpty();
    }
}
