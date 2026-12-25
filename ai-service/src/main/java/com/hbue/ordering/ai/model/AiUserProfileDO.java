package com.hbue.ordering.ai.model;

import lombok.Data;

import java.time.LocalDateTime;

/**
 * AI 用户画像快照实体，对应 {@code ai_db.ai_user_profile}。
 *
 * <p>只保存从真实订单派生出的低敏统计结果（常点窗口 ID、口味中文标签、价格带与摘要文本），
 * 不复制订单号、商品明细、手机号或地址。画像按 {@code user_id} 唯一隔离。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
@Data
public class AiUserProfileDO {

    /** 自增主键。 */
    private Long id;

    /** 用户内部编号，唯一键约束，一个用户一份快照。 */
    private Long userId;

    /** 常点窗口内部编号，逗号分隔，最多 5 个；仅作内部结构化记录，不直接入模。 */
    private String favoriteWindowIds;

    /** 常点口味中文标签，逗号分隔，来自受控词表映射后的中文名。 */
    private String tasteTags;

    /** 常点价格带标签（如「10–20元」），按实付金额分桶众数得出。 */
    private String priceBand;

    /** 显式忌口标签；当前无显式忌口事实源时保持空串，绝不从购买缺失推断忌口。 */
    private String avoidTags;

    /** 入模用画像摘要纯文本（≤ maxSummaryChars），已剔除控制字符与边界标签。 */
    private String profileSummary;

    /** 画像版本，每次重算覆盖时递增 1。 */
    private Integer version;

    /** 统计窗口截止时间。 */
    private LocalDateTime sourceWindowAt;

    /** 失效时间；过期后不再入模，下次访问触发重算。 */
    private LocalDateTime expiresAt;

    /** 创建时间。 */
    private LocalDateTime createdAt;

    /** 最近更新时间。 */
    private LocalDateTime updatedAt;
}
