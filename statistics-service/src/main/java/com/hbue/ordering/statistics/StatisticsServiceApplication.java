package com.hbue.ordering.statistics;

import com.hbue.ordering.product.api.client.fallback.WindowInternalClientFallbackFactory;
import com.hbue.ordering.user.api.client.fallback.UserScopeInternalClientFallbackFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 统计服务启动入口。
 *
 * <p>本服务只扫描统计模块与公共能力，订单读取通过受令牌保护的 order-api 契约完成；
 * 经营报表额外使用 user-api 的范围契约与 product-api 的餐厅/档口契约解析数据范围。
 * 定时任务用于从本地 MySQL 汇总修复可重建的 Redis 排名缓存，以及管理端报表日/月预聚合的
 * 历史回填、按日增量、近端重建与事实对账（见 {@code StatisticsPreAggregationJobs}）。</p>
 */
@SpringBootApplication(scanBasePackages = {"com.hbue.ordering.statistics", "com.hbue.ordering.common"})
@EnableFeignClients(clients = {
        com.hbue.ordering.order.api.client.OrderSalesInternalClient.class,
        com.hbue.ordering.user.api.client.UserScopeInternalClient.class,
        com.hbue.ordering.product.api.client.WindowInternalClient.class,
        com.hbue.ordering.statistics.client.FavoriteStatisticsSourceClient.class
})
// Feign 客户端位于 user-api / product-api 包下，而本服务只扫描 statistics 与 common 包，
// 不会被组件扫描发现的降级工厂必须显式导入；否则启用 Sentinel Feign 时上下文缺少
// FallbackFactory Bean，客户端创建阶段即启动失败。OrderSalesInternalClient 未声明降级工厂。
@Import({UserScopeInternalClientFallbackFactory.class, WindowInternalClientFallbackFactory.class})
@EnableScheduling
public class StatisticsServiceApplication {
    /**
     * 启动统计服务并由 Spring 管理 HTTP、MQ、数据库和 Redis 投影组件。
     */
    public static void main(String[] args) {
        SpringApplication.run(StatisticsServiceApplication.class, args);
    }
}
