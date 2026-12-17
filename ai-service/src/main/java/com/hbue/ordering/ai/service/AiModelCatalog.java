package com.hbue.ordering.ai.service;

import jakarta.annotation.PostConstruct;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 当前生效的模型提供方与模型名解析器。
 *
 * <p>Spring AI 2.1.0 用 {@code spring.ai.model.chat} 选择唯一生效的 ChatModel：
 * Ollama 的取值是 {@code ollama}、SAA DashScope 是 {@code dashscope}、OpenAI
 * 兼容协议是 {@code openai}。三套 starter 同时存在于类路径时，只有选择器匹配的
 * 一套会装配，其余保持关闭；本类只读取选择结果与对应模型名，用于调用审计，
 * 不参与模型 Bean 的创建，也不接触任何密钥。</p>
 *
 * <p>模型名属性在 Spring AI 2.1.0 已扁平化：分别为
 * {@code spring.ai.ollama.chat.model}、{@code spring.ai.dashscope.chat.model} 与
 * {@code spring.ai.openai.chat.model}，不再使用旧版的 {@code chat.options.model}。
 * 具体值由 application.yml 与环境变量提供。</p>
 *
 * <p>除聊天模型外，这里也解析固定本地 embedding 模型名、向量集合名与维度。向量同步
 * 需要把模型名、维度与集合名写入登记表和文档 metadata，用于判断是否需要重建以及
 * 检索时定位集合；这些值只反映服务端配置，不允许请求参数覆盖。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
@Component
public class AiModelCatalog {

    /**
     * Spring AI 2.x 的聊天模型提供方选择器。
     */
    private static final String CHAT_PROVIDER_PROPERTY = "spring.ai.model.chat";

    /**
     * 提供方标识到其模型名配置键的映射。
     */
    private static final Map<String, String> CHAT_MODEL_PROPERTIES = Map.of(
            "ollama", "spring.ai.ollama.chat.model",
            "dashscope", "spring.ai.dashscope.chat.model",
            "openai", "spring.ai.openai.chat.model"
    );

    /**
     * 本地 embedding 模型名配置键。Embedding 固定走 Ollama，不随聊天模型提供方切换。
     */
    private static final String EMBEDDING_MODEL_PROPERTY = "spring.ai.ollama.embedding.model";

    /**
     * Milvus 集合名配置键；集合名只能包含字母、数字和下划线。
     */
    private static final String COLLECTION_NAME_PROPERTY = "spring.ai.vectorstore.milvus.collection-name";

    /**
     * Milvus 向量维度配置键；创建集合后不可直接修改，换模型必须使用新集合。
     */
    private static final String EMBEDDING_DIMENSION_PROPERTY =
            "spring.ai.vectorstore.milvus.embedding-dimension";

    /**
     * 未配置 embedding 模型名时的兜底展示值，与聊天模型保持一致，仅用于审计与日志，
     * 不代表模型真实可用。
     */
    private static final String UNKNOWN_VALUE = "unknown";

    /**
     * 当前本地 embedding 模型（batiai/qwen3-embedding:0.6b）的默认维度；仅当配置缺失或非法时作为兜底，
     * 正常启动由属性绑定校验保证值有效。
     */
    private static final int DEFAULT_EMBEDDING_DIMENSION = 1024;

    /**
     * 初始集合名默认值，与 ADR-0001 及 application.yml 保持一致。
     */
    private static final String DEFAULT_COLLECTION_NAME = "ai_menu_vectors_v1";

    /**
     * Spring 环境对象，用于读取已解析占位符后的模型配置。
     */
    private final Environment environment;

    /**
     * 创建模型目录解析器。
     *
     * @param environment Spring 环境对象
     */
    public AiModelCatalog(Environment environment) {
        this.environment = environment;
    }

    /**
     * 启动时校验提供方选择器，避免配置成 Spring AI 不识别的值后只在首次请求时
     * 才暴露成难以理解的「没有 ChatModel」启动错误。
     */
    @PostConstruct
    void validateProvider() {
        String provider = provider();
        if (!CHAT_MODEL_PROPERTIES.containsKey(provider)) {
            throw new IllegalStateException(
                    "不支持的 spring.ai.model.chat 取值：" + provider
                            + "（只允许 ollama、dashscope、openai）");
        }
    }

    /**
     * 获取当前生效的模型提供方标识。
     *
     * @return ollama、dashscope 或 openai
     */
    public String provider() {
        String value = environment.getProperty(CHAT_PROVIDER_PROPERTY, "ollama");
        return value == null ? "" : value.trim();
    }

    /**
     * 获取当前提供方对应的聊天模型名。
     *
     * <p>仅用于审计与响应展示；即使配置缺失也不影响 Spring AI 自身创建模型，
     * 此处返回 unknown 而不是抛异常，避免审计字段缺失反而阻断正常调用。</p>
     *
     * @return 模型名；未配置时为 unknown
     */
    public String model() {
        String property = CHAT_MODEL_PROPERTIES.get(provider());
        if (property == null) {
            return "unknown";
        }
        String value = environment.getProperty(property);
        return value == null || value.isBlank() ? "unknown" : value.trim();
    }

    /**
     * 获取当前固定使用的本地 embedding 模型名。
     *
     * <p>该值写入每个向量文档 metadata 与 {@code ai_vector_document.embedding_model}；
     * 模型切换后与旧登记不一致，会触发差量重算。模型实际是否已拉取不在启动时校验，
     * 避免离线环境阻断单轮对话；首次向量写入/检索失败时按 AI_503_05/06 返回。</p>
     *
     * @return embedding 模型名；未配置时为 unknown
     */
    public String embeddingModel() {
        String value = environment.getProperty(EMBEDDING_MODEL_PROPERTY);
        return value == null || value.isBlank() ? UNKNOWN_VALUE : value.trim();
    }

    /**
     * 获取 Spring AI Milvus 向量库使用的集合名。
     *
     * @return 集合名；未配置时为 ai_menu_vectors_v1
     */
    public String collectionName() {
        String value = environment.getProperty(COLLECTION_NAME_PROPERTY);
        return value == null || value.isBlank() ? DEFAULT_COLLECTION_NAME : value.trim();
    }

    /**
     * 获取向量集合的 embedding 维度。
     *
     * <p>登记表与 metadata 中的维度必须与实际集合一致；配置缺失或非正数时回退为
     * 1024。真正创建集合时 Spring AI 的配置绑定仍会校验该属性，不会放行非法配置。</p>
     *
     * @return 向量维度，默认 1024
     */
    public int embeddingDimension() {
        Integer value = environment.getProperty(EMBEDDING_DIMENSION_PROPERTY, Integer.class);
        return value == null || value <= 0 ? DEFAULT_EMBEDDING_DIMENSION : value;
    }
}
