package com.hbue.ordering.ai.config;

import jakarta.annotation.PostConstruct;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * S6 工单向量检索与回复草稿配置（{@code ai.ticket.*}）。
 *
 * <p>工单向量使用独立于菜单、知识库的 Milvus 集合，避免含投诉原文的文本污染公共检索域。
 * 本配置只控制索引文本长度、召回参数与开关；工单分类白名单与处理人数据范围由
 * support-service 在调用前后分别提供与复核，本类不重复维护分类清单。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
@Data
@Component
@ConfigurationProperties(prefix = "ai.ticket")
public class AiTicketProperties {

    /** 工单向量功能总开关；关闭时不初始化集合，索引与相似检索接口返回向量不可用。 */
    private boolean enabled = true;

    /** 独立 Milvus 集合名，必须与菜单集合、知识库集合互不相同。 */
    private String collectionName = "ai_ticket_vectors_v1";

    /** 相似工单默认返回条数。 */
    private int defaultTopK = 5;

    /** 相似工单单次返回的最大条数。 */
    private int maxTopK = 20;

    /** COSINE 相似度阈值，低于该值的向量候选不返回。 */
    private double minSimilarity = 0.35;

    /**
     * 候选放大倍数：Milvus 先按 topK * recallMultiplier 召回，再由 support-service
     * 剔除越权餐厅与不存在工单；倍数过低会导致过滤后不足 topK 条。
     */
    private int recallMultiplier = 4;

    /** 向量化文本的最大码点数（只含分类标签与脱敏后的问题描述/学生补充）。 */
    private int maxIndexTextChars = 1000;

    /** 相似命中项返回给调用方的问题摘要最大码点数。 */
    private int maxHitTextChars = 400;

    /** 生成回复草稿时允许输入的问题描述最大码点数（学生原始描述上限 1000 字，留出补充余量）。 */
    private int maxDraftInputChars = 1500;

    /** 单工单索引互斥租约秒数，避免并发重复索引同一工单。 */
    private long lockLeaseSeconds = 60;

    /**
     * 启动时校验范围；非法配置直接阻止启动，不放到运行期静默截断。
     */
    @PostConstruct
    public void validate() {
        if (collectionName == null || !collectionName.matches("[A-Za-z_][A-Za-z0-9_]*")) {
            throw new IllegalArgumentException("ai.ticket.collection-name 必须是合法 Milvus 集合名");
        }
        if (maxTopK < 1 || maxTopK > 50 || defaultTopK < 1 || defaultTopK > maxTopK) {
            throw new IllegalArgumentException("ai.ticket topK 范围不合法");
        }
        if (!Double.isFinite(minSimilarity) || minSimilarity < 0 || minSimilarity > 1) {
            throw new IllegalArgumentException("ai.ticket.min-similarity 必须在 0 到 1 之间");
        }
        if (recallMultiplier < 1 || recallMultiplier > 10) {
            throw new IllegalArgumentException("ai.ticket.recall-multiplier 必须在 1 到 10 之间");
        }
        if (maxIndexTextChars < 50 || maxHitTextChars < 20 || maxDraftInputChars < 100) {
            throw new IllegalArgumentException("ai.ticket 文本长度上限过小");
        }
        if (lockLeaseSeconds < 5 || lockLeaseSeconds > 600) {
            throw new IllegalArgumentException("ai.ticket.lock-lease-seconds 必须在 5 到 600 之间");
        }
    }
}
