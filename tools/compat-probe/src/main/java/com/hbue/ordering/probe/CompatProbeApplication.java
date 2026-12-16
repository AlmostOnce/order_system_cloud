package com.hbue.ordering.probe;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Spring Boot 4.x 框架兼容性探针启动类。
 *
 * <p>职责：作为一个与主干完全隔离的最小应用，把 Boot 4.1.3 + Spring Cloud 2025.1.0 +
 * Spring Cloud Alibaba 2025.1.0.0 + Spring AI 2.0.3 + Spring AI Alibaba 2.0.3.0
 * 这套版本组合装配起来，用于回答「这套组合能不能跑通」这一事实问题。</p>
 *
 * <p>为什么独立：探针不继承根 pom、不加入根 pom 的 modules，也不引用任何 common-* 模块。
 * 验证失败时直接删除本目录即可，不会在 27 个业务模块中留下回滚成本。</p>
 *
 * <p>验证结果需逐项回填到 FRAMEWORK_COMPAT_PROBE.md 第 6 节登记表，本章类本身不产生业务数据。</p>
 */
@SpringBootApplication
public class CompatProbeApplication {

    /**
     * 应用入口。
     *
     * @param args 启动参数，支持通过命令行切换 profile 或覆盖端口
     */
    public static void main(String[] args) {
        SpringApplication.run(CompatProbeApplication.class, args);
    }
}
