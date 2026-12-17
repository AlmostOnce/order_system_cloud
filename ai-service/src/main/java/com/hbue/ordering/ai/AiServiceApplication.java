package com.hbue.ordering.ai;

import com.hbue.ordering.ai.config.AiProperties;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * AI 服务启动入口。
 *
 * <p>本服务是独立的 AI 基础能力服务：统一装配 Spring AI 的模型客户端，承载场景开关、
 * Prompt 版本解析、输入防护、token 配额和模型调用审计。业务场景后续只通过本服务的
 * 场景级能力接入，不各自引入模型依赖；模型提供方由配置选择，业务代码只依赖
 * {@code ChatClient} 抽象。</p>
 *
 * <p>AI 是增强层，不是业务判据层：当前骨架不提供任何写业务数据的工具，也不把模型
 * 输出当作金额、库存、订单状态等事实来源。任何 AI 能力失败都应能退回确定性路径。</p>
 *
 * <p>扫描范围同时覆盖自身业务包与 {@code com.hbue.ordering.common}，以装配统一异常处理、
 * JWT 身份解析、请求串联过滤器和审计组件。数据访问仅通过 {@code ai.mapper} 下的
 * 注解 SQL 访问 {@code ai_db}，不跨库直连其它服务；菜单向量同步通过 product-api 的
 * Feign 契约只读获取商品快照，再经 Spring AI 的 VectorStore 抽象写入 Milvus。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
@SpringBootApplication(scanBasePackages = {"com.hbue.ordering.ai", "com.hbue.ordering.common"})
@EnableDiscoveryClient
// 只开放商品搜索快照契约与本服务自有的通知侧内部调用契约，不扫描其它服务的 Feign 客户端，避免装配无关依赖。
@EnableFeignClients(basePackages = {"com.hbue.ordering.product.api.searchclient", "com.hbue.ordering.ai.client"})
// 菜单向量启动补偿与定时对账依赖 @Scheduled；不启用时这些任务不会触发。
@EnableScheduling
@EnableConfigurationProperties(AiProperties.class)
@MapperScan("com.hbue.ordering.ai.mapper")
public class AiServiceApplication {

    /**
     * 启动 AI 服务并向 Nacos 注册实例。
     *
     * @param args Spring Boot 启动参数，可覆盖端口、数据库、Redis、模型提供方等配置
     */
    public static void main(String[] args) {
        // 各服务的 MyBatis-Plus 日志按服务名分开落盘，避免 Windows 下共享文件的滚动冲突。
        System.getProperties().putIfAbsent("JM.LOG.PATH", java.nio.file.Path.of(
                System.getProperty("user.home"), "logs", "order-system", "ai-service"
        ).toString());
        SpringApplication.run(AiServiceApplication.class, args);
    }
}
