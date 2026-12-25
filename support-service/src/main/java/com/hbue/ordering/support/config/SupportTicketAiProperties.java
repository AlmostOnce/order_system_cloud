package com.hbue.ordering.support.config;

import jakarta.annotation.PostConstruct;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 工单 AI 辅助参数（{@code support.ai.*}）。
 *
 * <p>只控制本服务的开关与条数上限；模型、Prompt 版本、向量集合名与相似度阈值由 ai-service 侧统一管理，
 * support-service 不重复配置模型参数，避免两端漂移。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
@Data
@Component
@ConfigurationProperties(prefix = "support.ai")
public class SupportTicketAiProperties {

    /** 工单 AI 辅助功能开关；关闭时不提供相似检索与草稿生成（不影响人工工单处理）。 */
    private boolean enabled = true;

    /** 学生提交工单或补充说明后是否在事务提交后自动触发向量索引更新。 */
    private boolean autoIndexOnChange = true;

    /** 相似工单默认返回条数。 */
    private int similarDefaultTopK = 5;

    /** 相似工单返回上限。 */
    private int similarMaxTopK = 10;

    /** 生成草稿时附带的最大相似参考条数（控制 Prompt token 成本）。 */
    private int draftSimilarTopK = 3;

    /** 手动补索引单批最大处理条数。 */
    private int indexSyncBatchSize = 50;

    /** 拼接向量化工单文本的最大长度（UTF-16 字符数上限保护）。 */
    private int indexTextMaxChars = 1000;

    /** 启动参数范围校验。 */
    @PostConstruct
    public void validate() {
        if (similarMaxTopK < 1 || similarMaxTopK > 20
                || similarDefaultTopK < 1 || similarDefaultTopK > similarMaxTopK) {
            throw new IllegalArgumentException("support.ai 相似工单条数范围不合法");
        }
        if (draftSimilarTopK < 0 || draftSimilarTopK > 10) {
            throw new IllegalArgumentException("support.ai.draft-similar-top-k 必须在 0 到 10 之间");
        }
        if (indexSyncBatchSize < 1 || indexSyncBatchSize > 200 || indexTextMaxChars < 100) {
            throw new IllegalArgumentException("support.ai 索引同步参数不合法");
        }
    }
}
