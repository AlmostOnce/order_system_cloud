package com.hbue.ordering.ai.messaging;

import com.hbue.ordering.ai.service.AiVectorMenuService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.support.ErrorMessage;

import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * 菜单向量增量刷新消费者单元测试。
 *
 * <p>固定三类契约：窗口级事件刷新整窗口、菜品级事件只刷新一条、非法载荷必须抛出
 * 以便进入死信；同时确认错误处理器不会吞掉异常，否则 Broker 不会重投。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
class ProductVectorRefreshConsumerTest {

    private AiVectorMenuService aiVectorMenuService;
    private Consumer<ProductSearchRefreshEvent> handler;

    /**
     * 初始化被测消费者与桩服务。
     */
    @BeforeEach
    void setUp() {
        aiVectorMenuService = mock(AiVectorMenuService.class);
        ProductVectorRefreshConsumer consumer = new ProductVectorRefreshConsumer(aiVectorMenuService);
        handler = consumer.productVectorRefresh();
    }

    /**
     * 窗口级事件（productId 为空）应刷新整个窗口。
     */
    @Test
    void shouldRefreshWindowWhenProductIdAbsent() {
        handler.accept(new ProductSearchRefreshEvent(1, "e-1", 10L, null));

        verify(aiVectorMenuService).syncMenuWindowIfIdle(10L);
    }

    /**
     * 菜品级事件只刷新对应菜品，不应触发整窗口刷新。
     */
    @Test
    void shouldRefreshSingleProductWhenProductIdPresent() {
        handler.accept(new ProductSearchRefreshEvent(1, "e-2", 10L, 5L));

        verify(aiVectorMenuService).syncMenuProductIfIdle(10L, 5L);
    }

    /**
     * 载荷非法时抛出异常，交由重投与死信处理，而不是静默丢弃。
     */
    @Test
    void shouldRejectInvalidEvent() {
        assertThrows(IllegalArgumentException.class, () -> handler.accept(null));
        assertThrows(IllegalArgumentException.class,
                () -> handler.accept(new ProductSearchRefreshEvent(2, "e-3", 10L, null)));
        assertThrows(IllegalArgumentException.class,
                () -> handler.accept(new ProductSearchRefreshEvent(1, "e-4", null, 5L)));
        verifyNoInteractions(aiVectorMenuService);
    }

    /**
     * 错误处理器必须重新抛出，否则 Broker 收不到失败信号、消息不会重投。
     */
    @Test
    void shouldRethrowFromErrorHandler() {
        ProductVectorRefreshConsumer consumer = new ProductVectorRefreshConsumer(aiVectorMenuService);
        Consumer<ErrorMessage> errorHandler = consumer.productVectorRefreshRetryError();

        IllegalStateException exception = assertThrows(IllegalStateException.class,
                () -> errorHandler.accept(new ErrorMessage(new RuntimeException("boom"))));

        assertTrue(exception.getMessage().contains("菜单向量增量刷新失败"));
    }

    /**
     * 校验事件有效性判定的边界：版本与窗口缺一不可。
     */
    @Test
    void shouldValidateEventFields() {
        assertTrue(new ProductSearchRefreshEvent(1, "e-5", 10L, null).valid());
        assertTrue(new ProductSearchRefreshEvent(1, "e-6", 10L, 1L).valid());
        assertFalse(new ProductSearchRefreshEvent(1, "e-7", null, null).valid());
        assertFalse(new ProductSearchRefreshEvent(0, "e-8", 10L, null).valid());
        assertEquals(1, new ProductSearchRefreshEvent(1, "e-9", 10L, null).version());
    }
}
