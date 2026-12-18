package com.hbue.ordering.ai.service;

/**
 * 当前生效的模型提供方与模型名解析服务。
 *
 * <p>Spring AI 2.1.0 用 {@code spring.ai.model.chat} 选择唯一生效的 ChatModel：
 * Ollama 的取值是 {@code ollama}、SAA DashScope 是 {@code dashscope}、OpenAI
 * 兼容协议是 {@code openai}。本服务只读取选择结果与对应模型名，用于调用审计与
 * 降级链装配，不参与模型 Bean 的创建，也不接触任何密钥。</p>
 *
 * <p>除聊天模型外，这里也解析固定本地 embedding 模型名、向量集合名与维度。向量同步
 * 需要把模型名、维度与集合名写入登记表和文档 metadata，用于判断是否需要重建以及
 * 检索时定位集合；这些值只反映服务端配置，不允许请求参数覆盖。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
public interface AiModelCatalog {

    /**
     * 获取当前生效的模型提供方标识。
     *
     * @return ollama、dashscope 或 openai
     */
    String provider();

    /**
     * 获取当前提供方对应的聊天模型名。
     *
     * @return 模型名；未配置时为 unknown
     */
    String model();

    /**
     * 获取当前固定使用的本地 embedding 模型名。
     *
     * @return embedding 模型名；未配置时为 unknown
     */
    String embeddingModel();

    /**
     * 获取 Spring AI Milvus 向量库使用的集合名。
     *
     * @return 集合名；未配置时为默认值
     */
    String collectionName();

    /**
     * 获取向量集合的 embedding 维度。
     *
     * @return 向量维度；配置缺失或非法时返回默认维度
     */
    int embeddingDimension();
}
