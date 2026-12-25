package com.hbue.ordering.support.vo;

import java.time.LocalDateTime;

/**
 * 管理端相似工单参考视图。
 *
 * <p>每一项都已通过当前操作者的 {@code SupportScopeService.requireAccessible} 校验，
 * 不含学生手机号等未脱敏字段；{@code latestStaffReply} 是历史工单最近一条公开回复摘要，
 * 仅供处理人参考，不会自动复制到回复输入框。</p>
 *
 * @param ticketId          相似工单公开 UUID
 * @param displayNo         展示短编号（前 8 位十六进制大写）
 * @param type              工单类型编码
 * @param typeLabel         工单类型中文名
 * @param category          分类编码
 * @param categoryLabel     分类中文名
 * @param status            工单状态编码
 * @param statusLabel       工单状态中文名
 * @param similarity        向量相似度（0~1）
 * @param description       脱敏后的问题摘要
 * @param latestStaffReply  最近一条员工公开回复摘要（未回复过为空串）
 * @param createdAt         相似工单创建时间
 */
public record SimilarTicketVO(
        String ticketId,
        String displayNo,
        String type,
        String typeLabel,
        String category,
        String categoryLabel,
        String status,
        String statusLabel,
        double similarity,
        String description,
        String latestStaffReply,
        LocalDateTime createdAt) {
}
