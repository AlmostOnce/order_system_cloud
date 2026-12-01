package com.hbue.ordering.audit;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;

/**
 * 审计服务启动入口。
 *
 * <p>本服务只做三件事：消费 {@code audit-events-v1} 并落库、向系统管理员提供只读查询、
 * 为后续的导出与留存策略预留归属。它不调用任何业务服务，也不参与任何业务事务，
 * 因此不开启 Feign 与定时任务；留存清理落地时再补 {@code @EnableScheduling}。</p>
 *
 * <p>它是全平台唯一持有 {@code audit_db} 连接的服务，连接账号 {@code audit_writer}
 * 只有 {@code INSERT} / {@code SELECT}，这是「写审计的程序删不掉审计」的物理保证。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
@SpringBootApplication(scanBasePackages = {"com.hbue.ordering.audit", "com.hbue.ordering.common"})
@EnableDiscoveryClient
@MapperScan("com.hbue.ordering.audit.mapper")
public class AuditServiceApplication {

    /**
     * 启动审计服务。
     *
     * @param args 启动参数
     */
    public static void main(String[] args) {
        // 各服务隔离 Nacos 与 MyBatis 客户端日志，避免 Windows 下共享文件滚动冲突。
        System.getProperties().putIfAbsent("JM.LOG.PATH", java.nio.file.Path.of(
                System.getProperty("user.home"), "logs", "order-system", "audit-service"
        ).toString());
        SpringApplication.run(AuditServiceApplication.class, args);
    }
}
