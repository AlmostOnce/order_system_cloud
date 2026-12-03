package com.hbue.ordering.user.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 管理员更新某对象举报状态的请求体。
 *
 * @param targetType 举报对象类型
 * @param targetId   对象公开标识
 * @param status     目标状态
 * @author order-system
 * @date 2026-12-03
 */
public record ResolveReportRequest(
        @NotBlank @Size(max = 24) String targetType,
        @NotBlank @Size(max = 512) String targetId,
        @NotBlank @Size(max = 16) String status
) {
}
