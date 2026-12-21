package com.hbue.ordering.ai.client.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;

/**
 * 用户优惠券的 AI 工具视图。
 *
 * <p>只保留券面与有效期信息，供模型回答「我有哪些券、能否使用」；不包含用户编号。</p>
 *
 * @param userCouponId   用户券主键
 * @param title          券标题
 * @param minSpend       使用门槛金额
 * @param discountAmount 优惠金额
 * @param scopeType      适用范围类型
 * @param validUntil     有效期截止（字符串形式，仅用于展示）
 * @param status         券状态
 * @author order-system
 * @date 2026-12-21
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AiUserCouponView(Long userCouponId, String title, BigDecimal minSpend,
                               BigDecimal discountAmount, String scopeType,
                               String validUntil, String status) {
}
