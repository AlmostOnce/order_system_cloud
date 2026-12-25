package com.hbue.ordering.ai.model;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * AI 长期偏好记忆台账实体，对应 {@code ai_db.ai_user_memory}。
 *
 * <p>台账是 L3 长期记忆的事实源：向量库只保存 {@code docId} 对应的正文向量，
 * 召回命中后必须回查本表确认条目仍为 {@code ACTIVE} 且未过期。写入顺序固定为
 * 「先插入 PENDING 台账（预生成 docId）→ 写 Milvus → 更新为 ACTIVE」，删除顺序固定为
 * 「先删向量 → 再删台账」，避免出现台账已删但向量残留的幽灵记忆。</p>
 *
 * <p>状态取值：{@code PENDING} 待写向量；{@code ACTIVE} 已生效；{@code DELETING}
 * 账号注销清理中（向量或台账删除失败时保留，供定时重试任务再次处理）。</p>
 *
 * @author order-system
 * @date 2026-12-25
 */
@Data
public class AiUserMemoryDO {

    /** 自增主键，也是用户侧删除单条记忆使用的编号。 */
    private Long id;

    /** 用户内部编号，只由登录上下文注入，隔离过滤与归属校验都依赖该列。 */
    private Long userId;

    /** 记忆类型，当前仅允许 {@code EXPLICIT_PREFERENCE}（L3-C3）。 */
    private String memoryType;

    /** 记忆正文，已脱敏且不超过 120 字，不含手机号、地址、订单号、金额或指令性句式。 */
    private String content;

    /** 写入来源，仅允许 USER_STATEMENT / BUSINESS_CONFIRMED / ADMIN，禁止 MODEL_INFERRED。 */
    private String source;

    /** 置信度，显式表达与用户确认固定为 1.000。 */
    private BigDecimal confidence;

    /** 正文 SHA-256，与 user_id 组成唯一键，用于同用户相同内容去重。 */
    private String contentHash;

    /** 独立 Milvus 集合名，写入时记录实际使用的集合，便于排查与切换。 */
    private String collectionName;

    /** Milvus 向量主键，插入台账时预生成 UUID，保证任何阶段都能按主键定位并删除向量。 */
    private String docId;

    /** 生成向量使用的 embedding 模型名。 */
    private String embeddingModel;

    /** 向量维度。 */
    private Integer embeddingDimension;

    /** 状态：PENDING / ACTIVE / DELETING。 */
    private String status;

    /** 固定过期时间（默认写入后 90 天），不随召回续期；到期由清理任务物理删除向量与台账。 */
    private LocalDateTime expiresAt;

    /** 创建时间。 */
    private LocalDateTime createdAt;

    /** 最近更新时间。 */
    private LocalDateTime updatedAt;
}
