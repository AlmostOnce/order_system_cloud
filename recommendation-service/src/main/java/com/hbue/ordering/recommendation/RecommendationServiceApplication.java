package com.hbue.ordering.recommendation;

import com.hbue.ordering.stock.api.client.fallback.StockServiceClientFallbackFactory;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 首页推荐服务启动入口，扫描推荐域实现和项目公共安全/响应能力。
 */
@SpringBootApplication(scanBasePackages = {"com.hbue.ordering.recommendation", "com.hbue.ordering.common"})
@MapperScan("com.hbue.ordering.recommendation.mapper")
@EnableFeignClients(basePackages = {"com.hbue.ordering.product.api.recommendationclient",
        "com.hbue.ordering.recommendation.client", "com.hbue.ordering.stock.api.client"})
// StockServiceClient 声明了 fallbackFactory，降级工厂位于 stock-api 包下，
// 不在本服务的组件扫描范围内；启用 Sentinel Feign 时必须显式导入该 Bean，
// 否则客户端创建阶段会因找不到 FallbackFactory 而导致服务启动失败。
@Import(StockServiceClientFallbackFactory.class)
@EnableScheduling
public class RecommendationServiceApplication {
    /**
     * 启动推荐服务及其目录投影、HTTP、RocketMQ 与数据库适配器。
     */
    public static void main(String[] args) {
        SpringApplication.run(RecommendationServiceApplication.class, args);
    }
}
