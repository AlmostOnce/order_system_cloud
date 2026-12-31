package com.hbue.ordering.statistics.messaging;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 收藏榜消息契约校验与版本解析的单元测试。
 *
 * <p>纯值对象测试，不启动 Spring 容器、不连接数据库与 MQ。</p>
 */
class FavoriteStatisticsMessageTest {

    /**
     * 变更时间样本。
     */
    private static final LocalDateTime CHANGED_AT = LocalDateTime.of(2026, 12, 29, 10, 0, 0);

    /**
     * 构造一条合法菜品收藏事件。
     *
     * @return 合法事件
     */
    private static FavoriteStatisticsMessage productEvent() {
        return new FavoriteStatisticsMessage("favorite:123", 7L, "PRODUCT", 12L, true, CHANGED_AT);
    }

    /**
     * 合法事件通过校验并解析出发件箱数值版本。
     */
    @Test
    void validProductEventParsesSourceVersion() {
        FavoriteStatisticsMessage event = productEvent();

        assertTrue(event.valid());
        assertEquals(123L, event.sourceVersion());
    }

    /**
     * 窗口收藏事件也是合法事件，由消费层决定跳过写入统计表。
     */
    @Test
    void windowEventIsValidForFiltering() {
        FavoriteStatisticsMessage event = new FavoriteStatisticsMessage(
                "favorite:9", 7L, "WINDOW", 3L, false, CHANGED_AT);

        assertTrue(event.valid());
        assertEquals("WINDOW", event.targetType());
    }

    /**
     * 非法事件键、非法目标类型、缺失字段或非正编号都必须判为非法。
     */
    @Test
    void invalidFieldsAreRejected() {
        assertFalse(new FavoriteStatisticsMessage("order:1", 7L, "PRODUCT", 12L, true, CHANGED_AT).valid());
        assertFalse(new FavoriteStatisticsMessage("favorite:0", 7L, "PRODUCT", 12L, true, CHANGED_AT).valid());
        assertFalse(new FavoriteStatisticsMessage("favorite:012", 7L, "PRODUCT", 12L, true, CHANGED_AT).valid());
        assertFalse(new FavoriteStatisticsMessage("favorite:123", 0L, "PRODUCT", 12L, true, CHANGED_AT).valid());
        assertFalse(new FavoriteStatisticsMessage("favorite:123", 7L, "PRODUCT", 0L, true, CHANGED_AT).valid());
        assertFalse(new FavoriteStatisticsMessage("favorite:123", 7L, "CATEGORY", 12L, true, CHANGED_AT).valid());
        assertFalse(new FavoriteStatisticsMessage("favorite:123", 7L, "PRODUCT", 12L, null, CHANGED_AT).valid());
        assertFalse(new FavoriteStatisticsMessage("favorite:123", 7L, "PRODUCT", 12L, true, null).valid());
    }

    /**
     * 超出 long 范围的版本号必须显式抛错，不得截断或回绕。
     */
    @Test
    void overflowVersionIsRejected() {
        FavoriteStatisticsMessage event = new FavoriteStatisticsMessage(
                "favorite:9999999999999999999", 7L, "PRODUCT", 12L, true, CHANGED_AT);

        assertThrows(IllegalArgumentException.class, event::sourceVersion);
    }
}
