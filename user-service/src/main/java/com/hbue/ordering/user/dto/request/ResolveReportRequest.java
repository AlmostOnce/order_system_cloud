package com.hbue.ordering.user.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 管理员更新某对象举报状态的请求体。
 *
 * <p>{@code action} 与 {@code status} 分工不同：状态只是队列标记，动作会真的改动
 * 被举报内容（隐藏评论、重置头像、重置昵称）。不携带动作时只更新状态。</p>
 *
 * @param targetType 举报对象类型
 * @param targetId   对象公开标识
 * @param status     目标状态
 * @param action     可选处置动作编码，可空表示只更新状态
 * @author order-system
 * @date 2026-12-03
 */
public record ResolveReportRequest(
        @NotBlank @Size(max = 24) String targetType,
        @NotBlank @Size(max = 512) String targetId,
        @NotBlank @Size(max = 16) String status,
        @Size(max = 32) String action
) {
}
