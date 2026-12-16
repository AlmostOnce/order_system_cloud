package com.hbue.ordering.common.web.seata;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.type.filter.AnnotationTypeFilter;

import java.lang.reflect.Field;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Seata 2.7.x 在 Spring Boot 4.2 上的环境后处理器注册兼容桥。
 *
 * <p>背景：Seata 的 spring starter 需要在环境准备阶段（{@link EnvironmentPostProcessor}）
 * 把「配置前缀 → @ConfigurationProperties 类」登记到静态映射表
 * {@code StarterConstants.PROPERTY_BEAN_MAP}，供运行期
 * {@code SpringBootConfigurationProvider} 解析 {@code seata.*} 配置时反查属性类。
 * 该初始化的原始实现位于 Seata 自带的 {@code SeataCoreEnvironmentPostProcessor} 与
 * {@code SeataClientEnvironmentPostProcessor}，两者通过 {@code META-INF/spring.factories}
 * 的旧键 {@code org.springframework.boot.env.EnvironmentPostProcessor} 注册。</p>
 *
 * <p>Spring Boot 4.2 把接口从 {@code org.springframework.boot.env} 迁到
 * {@code org.springframework.boot}，旧键不再被读取（旧接口类也已从 spring-boot 中移除），
 * 导致 Seata 的两个后处理器根本不执行，映射表为空；运行期读取 {@code seata.config.file}
 * 等配置时抛出 "{@code PropertyClass for prefix: [seata.config.file] should not be null}"。
 * 本类以 Boot 4.2 的新接口名和新的注册键补做这一初始化，属于对第三方内部注册机制的补偿，
 * 不修改 Seata 的配置绑定、数据源代理或事务逻辑。</p>
 *
 * <p>实现约定：</p>
 * <ul>
 *   <li>未引入 Seata 的服务（类路径无 {@code StarterConstants}）直接跳过，不影响启动；</li>
 *   <li>映射表已被其他途径填充时（例如 Seata 未来版本自行适配 Boot 4.2）不做任何写入，
 *       使本桥自动退化为空操作，便于后续直接删除；</li>
 *   <li>Seata 存在但扫描不到任何属性类时立即抛错中止启动，避免 Seata 带着空映射表
 *       在更晚的阶段以更难定位的异常失败；</li>
 *   <li>依赖 Seata 内部包名与静态字段名，升级 Seata 后需回归验证本类；
 *       当 Seata 官方适配 Boot 4.2 后应删除本类及 spring.factories 中的注册项。</li>
 * </ul>
 */
public class SeataBoot42EnvironmentPostProcessorBridge implements EnvironmentPostProcessor, Ordered {

    private static final Logger log = LoggerFactory.getLogger(SeataBoot42EnvironmentPostProcessorBridge.class);

    /** Seata 存放配置映射表的常量类全限定名，仅通过反射访问，避免公共模块编译期依赖 Seata。 */
    private static final String SEATA_STARTER_CONSTANTS = "org.apache.seata.spring.boot.autoconfigure.StarterConstants";

    /** Seata 配置映射表静态字段名（HashMap<配置前缀, 属性类>）。 */
    private static final String SEATA_PROPERTY_BEAN_MAP_FIELD = "PROPERTY_BEAN_MAP";

    /** Seata 属性类所在包；递归扫描其下全部 @ConfigurationProperties 类。 */
    private static final String SEATA_PROPERTIES_PACKAGE = "org.apache.seata.spring.boot.autoconfigure.properties";

    /**
     * 不在上述属性包内、但 Seata 自带后处理器会手工登记的两项映射。
     * 仅当对应类存在于类路径时才登记，保证服务端/裁剪依赖场景不受影响。
     */
    private static final Map<String, String> EXTRA_PROPERTY_BEAN_ENTRIES = new LinkedHashMap<>();

    static {
        EXTRA_PROPERTY_BEAN_ENTRIES.put("seata.tcc.fence", "org.apache.seata.rm.fence.SpringFenceConfig");
        EXTRA_PROPERTY_BEAN_ENTRIES.put("seata.saga.state-machine", "org.apache.seata.saga.engine.StateMachineConfig");
    }

    /**
     * 在环境准备阶段补齐 Seata 的配置前缀映射表。
     *
     * @param environment 当前 Spring 应用环境；本方法只读取类路径结构，不修改环境属性
     * @param application 当前应用实例；本方法不依赖其状态
     */
    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        ClassLoader classLoader = Thread.currentThread().getContextClassLoader();
        if (classLoader == null) {
            classLoader = getClass().getClassLoader();
        }

        Field mapField;
        Map<Object, Object> propertyBeanMap;
        try {
            Class<?> constantsClass = Class.forName(SEATA_STARTER_CONSTANTS, false, classLoader);
            mapField = constantsClass.getField(SEATA_PROPERTY_BEAN_MAP_FIELD);
            Object value = mapField.get(null);
            if (!(value instanceof Map<?, ?>)) {
                throw new IllegalStateException("Seata 常量 " + SEATA_STARTER_CONSTANTS + "."
                        + SEATA_PROPERTY_BEAN_MAP_FIELD + " 不是 Map 类型，无法写入配置映射");
            }
            @SuppressWarnings("unchecked")
            Map<Object, Object> cast = (Map<Object, Object>) value;
            propertyBeanMap = cast;
        } catch (ClassNotFoundException e) {
            // 未引入 Seata 的服务：桥不介入，保持无副作用。
            return;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("无法访问 Seata 配置映射表 " + SEATA_STARTER_CONSTANTS + "."
                    + SEATA_PROPERTY_BEAN_MAP_FIELD + "，Seata 内部结构可能已变更", e);
        }

        // 与 Seata 自带后处理器可能并存的场景（例如 Seata 未来版本自行适配 Boot 4.2）：
        // 映射表已有内容即视为已完成初始化，本桥不再写入，避免重复扫描或覆盖。
        synchronized (propertyBeanMap) {
            if (!propertyBeanMap.isEmpty()) {
                log.debug("Seata 配置映射表已由其他途径填充（{} 条），跳过 Boot 4.2 兼容桥", propertyBeanMap.size());
                return;
            }

            Map<String, Class<?>> scanned = scanSeataProperties(classLoader);
            if (scanned.isEmpty()) {
                throw new IllegalStateException("Seata 配置前缀映射为空：包 " + SEATA_PROPERTIES_PACKAGE
                        + " 下未扫描到 @ConfigurationProperties 类，Seata 内部结构可能已变更，"
                        + "请检查 common-web 的 SeataBoot42EnvironmentPostProcessorBridge");
            }

            propertyBeanMap.putAll(scanned);
            addExtraEntries(propertyBeanMap, classLoader);

            log.info("Seata Boot 4.2 兼容桥已填充 {} 个配置前缀（含别名共 {} 条映射）",
                    scanned.size(), propertyBeanMap.size());
        }
    }

    /**
     * 扫描 Seata 属性包，生成「前缀 → 属性类」映射。
     * 同时登记短横线转驼峰后的别名：Seata 内部部分查询使用驼峰键
     * （例如 {@code seata.transport.threadFactory} 与注解前缀 {@code seata.transport.thread-factory} 不一致）。
     *
     * @param classLoader 用于加载属性类的类加载器
     * @return 前缀到属性类的映射；扫描不到时为空 Map
     */
    private Map<String, Class<?>> scanSeataProperties(ClassLoader classLoader) {
        Map<String, Class<?>> result = new LinkedHashMap<>();
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(ConfigurationProperties.class));

        for (var candidate : scanner.findCandidateComponents(SEATA_PROPERTIES_PACKAGE)) {
            String className = candidate.getBeanClassName();
            if (className == null) {
                continue;
            }
            Class<?> propertyClass;
            try {
                propertyClass = Class.forName(className, false, classLoader);
            } catch (ClassNotFoundException e) {
                throw new IllegalStateException("无法加载 Seata 属性类 " + className, e);
            }
            ConfigurationProperties annotation = propertyClass.getAnnotation(ConfigurationProperties.class);
            if (annotation == null || annotation.prefix().isEmpty()) {
                continue;
            }
            String prefix = annotation.prefix();
            result.put(prefix, propertyClass);

            String camelPrefix = toCamelCase(prefix);
            if (!camelPrefix.equals(prefix)) {
                result.put(camelPrefix, propertyClass);
            }
        }
        return result;
    }

    /**
     * 登记属性包之外、Seata 自带后处理器会手工写入的映射项。
     * 单个类缺失时跳过，不影响主映射表。
     *
     * @return 实际写入的条目数
     */
    private int addExtraEntries(Map<Object, Object> propertyBeanMap, ClassLoader classLoader) {
        int added = 0;
        for (Map.Entry<String, String> entry : EXTRA_PROPERTY_BEAN_ENTRIES.entrySet()) {
            try {
                Class<?> clazz = Class.forName(entry.getValue(), false, classLoader);
                propertyBeanMap.put(entry.getKey(), clazz);
                added++;
            } catch (ClassNotFoundException e) {
                log.debug("Seata 可选配置类 {} 不在类路径，跳过映射 {}", entry.getValue(), entry.getKey());
            }
        }
        if (added == 0) {
            log.warn("Seata 配置映射表未找到 seata.tcc.fence / seata.saga.state-machine 对应类，仅使用包扫描结果");
        }
        return added;
    }

    /** 将短横线风格前缀转换为点分驼峰风格，兼容 Seata 内部两套按键查询写法。 */
    private static String toCamelCase(String kebab) {
        StringBuilder sb = new StringBuilder();
        boolean upperNext = false;
        for (int i = 0; i < kebab.length(); i++) {
            char c = kebab.charAt(i);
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

    /**
     * 设为最高优先级，确保早于 Seata 自动配置读取配置映射表。
     */
    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }
}
