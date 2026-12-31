package com.hbue.ordering.statistics.messaging;

import com.hbue.ordering.statistics.service.FavoriteProjectionService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.function.Consumer;

/**
 * 收藏榜单 RocketMQ 消费配置。
 *
 * <p>仅编排消息校验、目标类型过滤与投影调用；数据库异常向外抛出，由 Binder 按
 * {@code application-statistics-mq.yml} 配置的 16 次重投与死信策略处理，避免静默确认丢数据。</p>
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "statistics.messaging.enabled", havingValue = "true")
public class FavoriteStatisticsMessaging {

    /**
     * 收藏事件投影服务，负责同一事务内事实表与状态表的幂等写入。
     */
    private final FavoriteProjectionService projection;

    /**
     * 注入收藏投影服务。
     *
     * @param projection 收藏事件投影服务
     */
    public FavoriteStatisticsMessaging(FavoriteProjectionService projection) {
        this.projection = projection;
    }

    /**
     * 消费收藏变更事件：先校验格式，再跳过窗口（店铺）收藏，仅投影菜品收藏。
     *
     * <p>窗口收藏直接返回表示确认消费，不写入任何统计表；格式非法抛错进入重试/死信，
     * 由人工排查而不是静默丢弃。</p>
     *
     * @return 收藏事件消费函数
     */
    @Bean
    public Consumer<FavoriteStatisticsMessage> favoriteStatisticsChanged() {
        return event -> {
            if (event == null || !event.valid()) {
                throw new IllegalArgumentException("收藏榜单事件格式无效");
            }
            if (!"PRODUCT".equals(event.targetType())) {
                // 店铺/窗口收藏不影响菜品收藏榜，直接确认消费。
                return;
            }
            projection.applyEvent(event);
        };
    }
}
