package com.hbue.ordering.probe;

import com.alibaba.cloud.ai.dashscope.chat.DashScopeChatModel;
import com.alibaba.csp.sentinel.Entry;
import com.alibaba.csp.sentinel.SphU;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.seata.core.context.RootContext;
import org.apache.seata.spring.annotation.GlobalTransactionScanner;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.ai.ollama.OllamaEmbeddingModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.SpringBootVersion;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.serializer.GenericJacksonJsonRedisSerializer;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/**
 * 框架兼容性探针端点集合。
 *
 * <p>职责：每个端点对应 FRAMEWORK_COMPAT_PROBE.md 第 2.3 节的一个验证项，统一返回
 * {@code status}（ok / skipped / fail）以及该项的实际观测值。端点内部捕获 Throwable 并
 * 转成失败响应，避免单个验证项异常导致整个探测过程中断——这样一次启动就能看到尽可能多的结论。</p>
 *
 * <p>为什么所有依赖都用 {@link ObjectProvider} 延迟获取：某些自动配置在 Boot 4 上可能未生效
 * （例如 Seata、DashScope 无 Key），若构造期强制注入会直接让应用起不来，反而看不到其他项的结论。
 * 延迟获取后，缺失的 Bean 会被如实记录为 skipped / fail。</p>
 *
 * <p>边界：本类只用于验证，不承载任何业务逻辑，也不写入业务数据；Redis 探针写入后立即删除临时 key。</p>
 */
@RestController
@RequestMapping("/probe")
public class ProbeController {

    /**
     * Spring 环境，用于读取当前生效的配置项并判断某项能力是否开启。
     */
    private final Environment environment;

    /**
     * Boot 4 自动配置的 Jackson 3 JsonMapper（tools.jackson 命名空间）。
     * 注入它本身就是在验证 Boot 4 的 Jackson 自动配置是否可用。
     */
    private final JsonMapper jsonMapper;

    /**
     * 服务发现客户端（Spring Cloud 抽象）。Nacos 未启用或自动配置失败时可能为空。
     */
    private final ObjectProvider<DiscoveryClient> discoveryClientProvider;

    /**
     * Spring Data Redis 的字符串模板，用于验证连接与读写。
     */
    private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;

    /**
     * Spring AI 的 Ollama 聊天模型，Spring AI 2.0.3 自动配置产生。
     */
    private final ObjectProvider<OllamaChatModel> ollamaChatModelProvider;

    /**
     * Spring AI 的 Ollama 向量模型。
     */
    private final ObjectProvider<OllamaEmbeddingModel> ollamaEmbeddingModelProvider;

    /**
     * SAA DashScope 聊天模型，仅在配置了 API Key 且自动配置成功时存在。
     */
    private final ObjectProvider<DashScopeChatModel> dashScopeChatModelProvider;

    /**
     * Seata 全局事务扫描器。用于判断 Seata 自动配置在 Boot 4 上是否真正装配。
     */
    private final ObjectProvider<GlobalTransactionScanner> seataScannerProvider;

    /**
     * 构造注入探针依赖。
     *
     * @param environment                  Spring 环境
     * @param jsonMapper                   Boot 4 自动配置的 Jackson 3 映射器
     * @param discoveryClientProvider      服务发现客户端提供者
     * @param redisTemplateProvider        Redis 字符串模板提供者
     * @param ollamaChatModelProvider      Ollama 聊天模型提供者
     * @param ollamaEmbeddingModelProvider Ollama 向量模型提供者
     * @param dashScopeChatModelProvider   DashScope 聊天模型提供者
     * @param seataScannerProvider         Seata 扫描器提供者
     */
    public ProbeController(Environment environment,
                           JsonMapper jsonMapper,
                           ObjectProvider<DiscoveryClient> discoveryClientProvider,
                           ObjectProvider<StringRedisTemplate> redisTemplateProvider,
                           ObjectProvider<OllamaChatModel> ollamaChatModelProvider,
                           ObjectProvider<OllamaEmbeddingModel> ollamaEmbeddingModelProvider,
                           ObjectProvider<DashScopeChatModel> dashScopeChatModelProvider,
                           ObjectProvider<GlobalTransactionScanner> seataScannerProvider) {
        this.environment = environment;
        this.jsonMapper = jsonMapper;
        this.discoveryClientProvider = discoveryClientProvider;
        this.redisTemplateProvider = redisTemplateProvider;
        this.ollamaChatModelProvider = ollamaChatModelProvider;
        this.ollamaEmbeddingModelProvider = ollamaEmbeddingModelProvider;
        this.dashScopeChatModelProvider = dashScopeChatModelProvider;
        this.seataScannerProvider = seataScannerProvider;
    }

    /**
     * 验证框架能否启动。
     *
     * @return 应用名、Boot 版本、Java 版本与激活的 profile
     */
    @GetMapping("/ping")
    public Map<String, Object> ping() {
        Map<String, Object> result = baseResult();
        result.put("application", environment.getProperty("spring.application.name", "未配置"));
        result.put("bootVersion", SpringBootVersion.getVersion());
        result.put("javaVersion", System.getProperty("java.version"));
        result.put("activeProfiles", List.of(environment.getActiveProfiles()));
        return result;
    }

    /**
     * 验证 Nacos 服务注册与配置拉取。
     *
     * <p>DiscoveryClient 存在只说明自动配置成功；能查到实例才说明注册链路真实可用。
     * 配置拉取通过检查一个约定 key（probe.nacos.sample）是否进入 Environment 来判断。</p>
     *
     * @return 注册状态、实例数量与配置 key 是否存在
     */
    @GetMapping("/nacos")
    public Map<String, Object> nacos() {
        Map<String, Object> result = baseResult();
        String discoveryEnabled = environment.getProperty("spring.cloud.nacos.discovery.enabled", "true");
        result.put("discoveryEnabled", discoveryEnabled);
        result.put("serverAddr", environment.getProperty("spring.cloud.nacos.discovery.server-addr", "未配置"));
        result.put("configImport", environment.getProperty("spring.config.import", "未配置"));
        result.put("sampleKeyPresent", environment.containsProperty("probe.nacos.sample"));
        if (!Boolean.parseBoolean(discoveryEnabled)) {
            return skipped(result, "spring.cloud.nacos.discovery.enabled=false（默认最小启动模式）");
        }
        DiscoveryClient discoveryClient = discoveryClientProvider.getIfAvailable();
        if (discoveryClient == null) {
            return failed(result, "DiscoveryClient 未装配：Nacos 服务发现自动配置未生效");
        }
        try {
            List<String> instances = discoveryClient.getInstances("compat-probe").stream()
                    .map(instance -> instance.getUri().toString())
                    .toList();
            result.put("instanceCount", instances.size());
            result.put("instances", instances);
            if (instances.isEmpty()) {
                return failed(result, "服务已配置注册但查询不到 compat-probe 实例");
            }
            return result;
        } catch (Throwable error) {
            return failed(result, describe(error));
        }
    }

    /**
     * 验证 Boot 4 下 Jackson 3 的序列化与反序列化往返。
     *
     * <p>测试对象包含 java.time 类型、枚举、嵌套对象与集合，用于确认 Jackson 3 的默认模块装配。
     * 字段完全一致（record equals）才算通过。</p>
     *
     * @return 序列化后的 JSON 与往返比较结果
     */
    @GetMapping("/jackson")
    public Map<String, Object> jackson() {
        Map<String, Object> result = baseResult();
        String json = "";
        try {
            ProbePayload payload = new ProbePayload(
                    "兼容探针",
                    Instant.parse("2026-12-11T05:00:00Z"),
                    LocalDate.of(2026, 12, 11),
                    ProbeLevel.HIGH,
                    new ProbeNested("nested", 42),
                    List.of("a", "b"));
            json = jsonMapper.writeValueAsString(payload);
            ProbePayload restored = jsonMapper.readValue(json, ProbePayload.class);
            result.put("mapperClass", jsonMapper.getClass().getName());
            result.put("json", json);
            result.put("roundTripEqual", payload.equals(restored));
            if (!payload.equals(restored)) {
                return failed(result, "序列化往返结果不一致");
            }
            return result;
        } catch (Throwable error) {
            result.put("json", json);
            result.put("roundTripEqual", false);
            return failed(result, describe(error));
        }
    }

    /**
     * 验证 Redis 序列化器与连接读写。
     *
     * <p>分两段：先用 Spring Data Redis 4 的 {@code GenericJacksonJsonRedisSerializer} 做一次纯内存
     * 序列化往返（不依赖 Redis 服务器），再通过 StringRedisTemplate 做一次真实写入-读取-删除。
     * 两段结果分别记录，便于区分「Jackson 3 集成问题」与「Redis 未启动」。</p>
     *
     * @return 序列化器往返结果与连接读写结果
     */
    @GetMapping("/redis")
    public Map<String, Object> redis() {
        Map<String, Object> result = baseResult();
        boolean serializerOk = false;
        try {
            GenericJacksonJsonRedisSerializer serializer = new GenericJacksonJsonRedisSerializer(jsonMapper);
            ProbePayload payload = new ProbePayload(
                    "redis-探针",
                    Instant.parse("2026-12-11T05:00:00Z"),
                    LocalDate.of(2026, 12, 11),
                    ProbeLevel.MEDIUM,
                    new ProbeNested("nested", 7),
                    List.of("redis"));
            byte[] bytes = serializer.serialize(payload);
            ProbePayload restored = serializer.deserialize(bytes, ProbePayload.class);
            serializerOk = payload.equals(restored);
            result.put("serializerClass", serializer.getClass().getName());
            result.put("serializerRoundTripEqual", serializerOk);
        } catch (Throwable error) {
            result.put("serializerRoundTripEqual", false);
            result.put("serializerError", describe(error));
        }
        result.put("serializerOk", serializerOk);

        StringRedisTemplate template = redisTemplateProvider.getIfAvailable();
        if (template == null) {
            result.put("connectionOk", false);
            result.put("connectionError", "StringRedisTemplate 未装配");
            return failed(result, "Redis 模板缺失");
        }
        try {
            String key = "compat-probe:ping";
            template.opsForValue().set(key, "pong");
            String value = template.opsForValue().get(key);
            template.delete(key);
            boolean connectionOk = "pong".equals(value);
            result.put("connectionOk", connectionOk);
            if (!connectionOk) {
                return failed(result, "Redis 写入后读回值不一致或为空");
            }
        } catch (Throwable error) {
            result.put("connectionOk", false);
            result.put("connectionError", describe(error));
            return failed(result, "Redis 连接或读写失败");
        }
        if (!serializerOk) {
            return failed(result, "Redis 已连通，但 Jackson 3 序列化器往返失败");
        }
        return result;
    }

    /**
     * 验证 Sentinel 核心链路是否能执行一次资源进入与退出。
     *
     * <p>在没有启动 Sentinel 控制台时，SphU 仍应工作（默认 slot chain）；如果启动即报
     * NoClassDefFoundError / NoSuchMethodError，则说明 Sentinel 与 Boot 4 不兼容。</p>
     *
     * @return 资源进入结果
     */
    @GetMapping("/sentinel")
    public Map<String, Object> sentinel() {
        Map<String, Object> result = baseResult();
        Entry entry = null;
        try {
            entry = SphU.entry("compat-probe-endpoint");
            result.put("entryAcquired", entry != null);
            result.put("resource", "compat-probe-endpoint");
            return result;
        } catch (Throwable error) {
            result.put("entryAcquired", false);
            return failed(result, describe(error));
        } finally {
            if (entry != null) {
                entry.exit();
            }
        }
    }

    /**
     * 检查 Seata 自动配置在 Boot 4 上的实际装配情况。
     *
     * <p>预期会暴露的关键事实：Seata 2.5.0 只通过 spring.factories 注册核心自动配置，
     * Boot 4 不再读取该文件，因此直接引入 starter 时 GlobalTransactionScanner 不会出现。
     * 若 probe.seata.bridge.enabled=true，则由桥接配置显式导入后再检查。</p>
     *
     * @return seata.enabled、桥接开关、扫描器 Bean 是否存在与当前 XID
     */
    @GetMapping("/seata")
    public Map<String, Object> seata() {
        Map<String, Object> result = baseResult();
        String seataEnabled = environment.getProperty("seata.enabled", "false");
        String bridgeEnabled = environment.getProperty("probe.seata.bridge.enabled", "false");
        boolean scannerPresent = seataScannerProvider.getIfAvailable() != null;
        result.put("seataEnabled", seataEnabled);
        result.put("bridgeEnabled", bridgeEnabled);
        result.put("scannerBeanPresent", scannerPresent);
        result.put("xid", RootContext.getXID());
        if (!Boolean.parseBoolean(seataEnabled)) {
            return skipped(result, "seata.enabled=false（默认最小启动模式或桥接验证未开启）");
        }
        if (!scannerPresent) {
            return failed(result, "seata.enabled=true 但 GlobalTransactionScanner 未装配："
                    + "Boot 4 不读取 spring.factories，需启动探针桥接或手工导入自动配置");
        }
        return result;
    }

    /**
     * 验证 Spring AI 2.0.3 调用本地 Ollama 聊天模型。
     *
     * @param q 测试问题，缺省使用固定问题
     * @return 模型回答
     */
    @GetMapping("/ai/chat")
    public Map<String, Object> aiChat(@RequestParam(name = "q", required = false, defaultValue = "用一句话说明什么是校园点餐系统") String q) {
        Map<String, Object> result = baseResult();
        OllamaChatModel model = ollamaChatModelProvider.getIfAvailable();
        if (model == null) {
            return failed(result, "OllamaChatModel 未装配");
        }
        try {
            String answer = ChatClient.create(model).prompt().user(q).call().content();
            result.put("model", environment.getProperty("spring.ai.ollama.chat.options.model", "未配置"));
            result.put("answer", answer);
            return answer == null || answer.isBlank() ? failed(result, "模型返回空回答") : result;
        } catch (Throwable error) {
            return failed(result, describe(error));
        }
    }

    /**
     * 验证 Spring AI 2.0.3 调用本地 Ollama 向量模型。
     *
     * @param q 测试文本
     * @return 实际向量维度（维度由所选模型决定，bge-m3 为 1024，nomic-embed-text 为 768）
     */
    @GetMapping("/ai/embedding")
    public Map<String, Object> aiEmbedding(@RequestParam(name = "q", required = false, defaultValue = "校园点餐") String q) {
        Map<String, Object> result = baseResult();
        OllamaEmbeddingModel model = ollamaEmbeddingModelProvider.getIfAvailable();
        if (model == null) {
            return failed(result, "OllamaEmbeddingModel 未装配");
        }
        try {
            float[] vector = model.embed(q);
            result.put("model", environment.getProperty("spring.ai.ollama.embedding.options.model", "未配置"));
            result.put("dimensions", vector == null ? 0 : vector.length);
            result.put("documentExpectedDimensionsForBgeM3", 1024);
            return vector == null || vector.length == 0 ? failed(result, "模型返回空向量") : result;
        } catch (Throwable error) {
            return failed(result, describe(error));
        }
    }

    /**
     * 验证 SAA 2.0.3.0 的 DashScope 云端通路。
     *
     * <p>未配置 AI_DASHSCOPE_API_KEY 时直接返回 skipped，不发起外网请求；
     * 配置了 Key 但自动装配失败时返回 fail 并说明原因。</p>
     *
     * @param q 测试问题
     * @return 千问模型回答
     */
    @GetMapping("/ai/cloud")
    public Map<String, Object> aiCloud(@RequestParam(name = "q", required = false, defaultValue = "用一句话说明什么是校园点餐系统") String q) {
        Map<String, Object> result = baseResult();
        String apiKey = environment.getProperty("spring.ai.dashscope.api-key", "");
        result.put("apiKeyConfigured", apiKey != null && !apiKey.isBlank());
        result.put("model", environment.getProperty("spring.ai.dashscope.chat.options.model", "未配置"));
        if (apiKey == null || apiKey.isBlank()) {
            return skipped(result, "未配置环境变量 AI_DASHSCOPE_API_KEY，跳过云端调用");
        }
        DashScopeChatModel model = dashScopeChatModelProvider.getIfAvailable();
        if (model == null) {
            return failed(result, "DashScopeChatModel 未装配：SAA 自动配置未生效");
        }
        try {
            String answer = ChatClient.create(model).prompt().user(q).call().content();
            result.put("answer", answer);
            return answer == null || answer.isBlank() ? failed(result, "模型返回空回答") : result;
        } catch (Throwable error) {
            return failed(result, describe(error));
        }
    }

    /**
     * 验证结构化输出（对应文档中的工具调用 / JSON Schema 验证项）。
     *
     * <p>最小链路先实现 {@code entity(Class)} 结构化输出；真正依赖模型工具调用能力的
     * {@code @Tool} 通路待本地模型满足参数规模后再补测。</p>
     *
     * @return 解析出的结构化对象与校验结果
     */
    @GetMapping("/ai/tool")
    public Map<String, Object> aiTool() {
        Map<String, Object> result = baseResult();
        OllamaChatModel model = ollamaChatModelProvider.getIfAvailable();
        if (model == null) {
            return failed(result, "OllamaChatModel 未装配");
        }
        try {
            ProbeStructuredAnswer answer = ChatClient.create(model).prompt()
                    .system("你是结构化输出测试助手，只返回符合 JSON Schema 的 JSON，不输出解释。")
                    .user("请按 JSON 返回：summary 为一句不超过20字的主题概括，confidence 为 0 到 100 的整数，"
                            + "tags 为最多 3 个字符串数组；主题：校园食堂点餐系统进行 Spring Boot 4 升级验证。")
                    .call()
                    .entity(ProbeStructuredAnswer.class);
            boolean valid = answer != null
                    && answer.summary() != null && !answer.summary().isBlank()
                    && answer.confidence() != null && answer.confidence() >= 0 && answer.confidence() <= 100
                    && answer.tags() != null && !answer.tags().isEmpty() && answer.tags().size() <= 3;
            result.put("answer", answer);
            result.put("schemaValid", valid);
            return valid ? result : failed(result, "结构化输出未满足 Schema 约束");
        } catch (Throwable error) {
            result.put("schemaValid", false);
            return failed(result, describe(error));
        }
    }

    /**
     * 构造统一的基础响应。
     *
     * @return 初始状态为 ok 的可变 Map
     */
    private Map<String, Object> baseResult() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "ok");
        return result;
    }

    /**
     * 标记为跳过。
     *
     * @param result 响应 Map
     * @param reason 跳过原因
     * @return 同一个 Map，便于链式返回
     */
    private Map<String, Object> skipped(Map<String, Object> result, String reason) {
        result.put("status", "skipped");
        result.put("reason", reason);
        return result;
    }

    /**
     * 标记为失败。
     *
     * @param result  响应 Map
     * @param message 失败原因
     * @return 同一个 Map，便于链式返回
     */
    private Map<String, Object> failed(Map<String, Object> result, String message) {
        result.put("status", "fail");
        result.put("error", message);
        return result;
    }

    /**
     * 把异常压缩成一行可读文本，带异常类名与消息，避免响应中充斥堆栈。
     *
     * @param error 捕获到的 Throwable
     * @return 异常描述
     */
    private String describe(Throwable error) {
        Throwable root = error;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        String message = root.getMessage();
        if (message == null || message.isBlank()) {
            return root.getClass().getName();
        }
        return root.getClass().getName() + ": " + message;
    }

    /**
     * Jackson 往返测试用 DTO：覆盖文本、时间、枚举、嵌套对象与集合。
     *
     * @param name      文本字段
     * @param instant   时间字段（java.time.Instant）
     * @param date      日期字段（java.time.LocalDate）
     * @param level     枚举字段
     * @param nested    嵌套对象
     * @param tags      字符串集合
     */
    public record ProbePayload(String name, Instant instant, LocalDate date, ProbeLevel level,
                               ProbeNested nested, List<String> tags) {
    }

    /**
     * 嵌套测试对象。
     *
     * @param label 文本标签
     * @param count 整数字段
     */
    public record ProbeNested(String label, int count) {
    }

    /**
     * 测试用枚举，验证 Jackson 3 的枚举序列化。
     */
    public enum ProbeLevel {
        LOW, MEDIUM, HIGH
    }

    /**
     * 结构化输出目标对象，用于校验模型返回的 JSON Schema 是否可被 Jackson 3 反序列化。
     *
     * @param summary    主题概括
     * @param confidence 置信度（0-100）
     * @param tags       标签列表
     */
    public record ProbeStructuredAnswer(String summary, Integer confidence, List<String> tags) {
    }
}
