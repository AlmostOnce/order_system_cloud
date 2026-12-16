package com.hbue.ordering.probe;

import org.apache.seata.spring.boot.autoconfigure.SeataAutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/**
 * Seata 核心自动配置在 Boot 4 下的显式桥接配置（仅探针验证用）。
 *
 * <p>背景与原因：Seata 2.5.0 的核心自动配置（{@code SeataAutoConfiguration} 等）只注册在
 * {@code META-INF/spring.factories} 的 {@code org.springframework.boot.autoconfigure.EnableAutoConfiguration}
 * 键下；而 Boot 4.1.3 的 {@code AutoConfigurationImportSelector} 只通过
 * {@code ImportCandidates.load} 读取 {@code META-INF/spring/...AutoConfiguration.imports}，
 * 不再读取 {@code spring.factories}。结果是 Seata starter 虽然出现在类路径中，
 * 自动装配却不会发生，{@code GlobalTransactionScanner} 不会创建。</p>
 *
 * <p>本配置只在 {@code probe.seata.bridge.enabled=true} 时显式导入 Seata 自动配置，
 * 用于回答「补齐注册后，Seata 2.5.0 的核心类在 Boot 4.1.3 上能否正常实例化」。
 * 默认关闭，因为创建 {@code GlobalTransactionScanner} 会触发 RM/TM 客户端初始化并尝试连接
 * TC（{@code 127.0.0.1:9109}），依赖外部基础设施。</p>
 *
 * <p>失败行为：桥接开启且基础设施不可用时，Seata 初始化异常会直接暴露在启动日志中；
 * 这属于验证时需要记录的结果，不应被静默吞掉。</p>
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "probe.seata.bridge", name = "enabled", havingValue = "true")
@Import(SeataAutoConfiguration.class)
public class SeataBoot4BridgeConfiguration {
}
