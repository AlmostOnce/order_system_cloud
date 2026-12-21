package com.hbue.ordering.ai.dto;

import java.time.LocalDateTime;

/**
 * 单条用户反馈视图。
 *
 * @param id           反馈主键
 * @param invocationId 关联的模型调用主键
 * @param rating       评价结果：1 赞，-1 踩
 * @param reason       可选原因说明
 * @param createdAt    首次提交时间
 * @author order-system
 * @date 2026-12-21
 */
public record AiFeedbackVO(
        Long id,
        Long invocationId,
        Integer rating,
        String reason,
        LocalDateTime createdAt
) {
}
