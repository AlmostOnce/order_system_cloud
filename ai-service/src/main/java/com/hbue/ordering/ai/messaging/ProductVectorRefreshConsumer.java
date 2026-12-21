package com.hbue.ordering.ai.messaging;

import com.hbue.ordering.ai.service.AiVectorMenuService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.support.ErrorMessage;

import java.util.function.Consumer;

/**
 * 消费商品目录变更事件，增量刷新菜单向量。
 *
 * <p>事件只是触发信号：每条消息都回查商品服务最新快照，再与登记表做内容哈希比对，
 * 因此重复投递、乱序到达都不会写错数据，天然幂等。窗口级事件（{@code productId} 为空）
 * 刷新整个窗口，菜品级事件只刷新一条。</p>
 *
 * <p>消费组 {@code ai-vector-menu-v1} 与 ES 索引（{@code product-search-index-v1}）、
 * 推荐（{@code recommendation-product-refresh-v1}）相互独立，三方都能收到同一条事件，
 * 互不抢占。</p>
 *
 * <p>失败处理遵循项目既有约定：绑定的 {@code max-attempts} 固定为 1，本类不吞异常，
 * 由错误处理器把异常抛出交给 RocketMQ 重投；重投耗尽后进入死信，最终一致性由每日
 * 全量对账兜底。抢不到同步租约不是失败——说明全量或另一个增量正在写，直接让消息
 * 确认，避免无意义的重投。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
@Configuration(proxyBeanMethods = false)
public class ProductVectorRefreshConsumer {

    /**
     * 菜单向量服务：增量刷新的实际执行者。
     */
    private final AiVectorMenuService aiVectorMenuService;

    /**
     * 创建事件消费者。
     *
     * @param aiVectorMenuService 菜单向量服务
     */
    public ProductVectorRefreshConsumer(AiVectorMenuService aiVectorMenuService) {
        this.aiVectorMenuService = aiVectorMenuService;
    }

    /**
     * 处理一条目录变更事件。
     *
     * <p>载荷非法时抛异常而不是静默丢弃：这类问题需要进入死信被人工发现，否则一次
     * 契约升级造成的字段变化会让向量库悄悄停止更新。租约被占时安静跳过，因为正在
     * 执行的同步会覆盖同一范围，且每日对账仍会收敛。</p>
     *
     * @return 事件消费函数
     */
    @Bean
    public Consumer<ProductSearchRefreshEvent> productVectorRefresh() {
        return event -> {
            if (event == null || !event.valid()) {
                throw new IllegalArgumentException("菜单向量刷新事件内容无效");
            }
            if (event.productId() == null) {
                aiVectorMenuService.syncMenuWindowIfIdle(event.windowId());
                return;
            }
            aiVectorMenuService.syncMenuProductIfIdle(event.windowId(), event.productId());
        };
    }

    /**
     * 消费失败的错误处理器：重新抛出以触发 Broker 重投。
     *
     * <p>Spring Cloud Stream 默认会把异常吞掉并只记日志，那样消息不会重投、也不会
     * 进死信。这里显式抛出，与 ES 索引刷新消费者的行为保持一致。</p>
     *
     * @return 错误处理函数
     */
    @Bean
    public Consumer<ErrorMessage> productVectorRefreshRetryError() {
        return error -> {
            throw new IllegalStateException("菜单向量增量刷新失败，交由 Broker 重试", error.getPayload());
        };
    }
}
