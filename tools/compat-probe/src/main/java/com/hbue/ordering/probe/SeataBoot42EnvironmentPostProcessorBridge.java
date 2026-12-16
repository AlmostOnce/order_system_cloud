package com.hbue.ordering.probe;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.type.filter.AnnotationTypeFilter;

import java.lang.reflect.Field;
import java.util.Map;

/**
 * 探针专用：验证 Spring Boot 4.2.0 下 Seata 2.7.0 能否被救活。
 *
 * 背景：Boot 4.2 把 EnvironmentPostProcessor 从 org.springframework.boot.env 包移到
 * org.springframework.boot，并改以新接口全限定名作为 spring.factories 键；Seata 2.7.0
 * 的 SeataCoreEnvironmentPostProcessor 仍注册在旧键下，因此不会执行，导致
 * StarterConstants.PROPERTY_BEAN_MAP 为空，启动时抛 PropertyClass should not be null。
 *
 * 本类扫描 Seata properties 包内的 @ConfigurationProperties，手工填充该 Map，
 * 以判断除该注册变化外，Seata 2.7.0 与 Boot 4.2.0 的运行时是否还有其他不兼容。
 */
@Order(Ordered.HIGHEST_PRECEDENCE)
public class SeataBoot42EnvironmentPostProcessorBridge implements EnvironmentPostProcessor, Ordered {

    private static final String SEATA_PROPERTIES_PACKAGE = "org.apache.seata.spring.boot.autoconfigure.properties";

    @Override
    @SuppressWarnings("unchecked")
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        try {
            Class<?> constants = Class.forName("org.apache.seata.spring.boot.autoconfigure.StarterConstants");
            Field mapField = constants.getField("PROPERTY_BEAN_MAP");
            Map<Object, Object> propertyBeanMap = (Map<Object, Object>) mapField.get(null);

            ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
            scanner.addIncludeFilter(new AnnotationTypeFilter(ConfigurationProperties.class));
            int loaded = 0;
            for (var candidate : scanner.findCandidateComponents(SEATA_PROPERTIES_PACKAGE)) {
                Class<?> clazz = Class.forName(candidate.getBeanClassName());
                ConfigurationProperties annotation = clazz.getAnnotation(ConfigurationProperties.class);
                if (annotation != null && !annotation.prefix().isEmpty()) {
                    propertyBeanMap.put(annotation.prefix(), clazz);
                    // Seata 部分查询键用驼峰（如 seata.transport.threadFactory），
                    // 而注解前缀为短横线风格（seata.transport.thread-factory），需同时登记别名。
                    String camel = toCamelCase(annotation.prefix());
                    if (!camel.equals(annotation.prefix())) {
                        propertyBeanMap.put(camel, clazz);
                    }
                    loaded++;
                }
            }
            System.out.println("[SeataBoot42Bridge] propertyBeanMap entries loaded = " + loaded);
        } catch (Throwable t) {
            System.err.println("[SeataBoot42Bridge] failed: " + t);
            throw new IllegalStateException("Seata Boot 4.2 bridge failed", t);
        }
    }

    /** 把短横线风格前缀转换为点分驼峰风格，兼容 Seata 内部按键名查询的两套写法。 */
    private static String toCamelCase(String kebab) {
        StringBuilder sb = new StringBuilder();
        boolean upperNext = false;
        for (char c : kebab.toCharArray()) {
            if (c == '-') {
                upperNext = true;
            } else if (upperNext) {
                sb.append(Character.toUpperCase(c));
                upperNext = false;
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }
}
