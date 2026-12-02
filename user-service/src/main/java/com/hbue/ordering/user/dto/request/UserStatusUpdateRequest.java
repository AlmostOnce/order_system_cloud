package com.hbue.ordering.user.dto.request;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 封禁或解封用户账号的请求 DTO（违规处置方案 §2.2）。
 *
 * <p>承载目标状态与可选的封禁截止时间，合法状态值由字段约束限定为
 * {@code 1}（启用/解封）或 {@code 0}（封禁）；操作者身份和目标用户 ID
 * 分别来自 JWT 与 URL 路径，不由请求体提供。</p>
 *
 * <p>{@code bannedUntil} 的服务端校验规则（DTO 校验无法跨字段表达，在 Service 层执行）：
 * 解封（status=1）时必须缺省，携带返回 400；封禁（status=0）时可缺省（表示永久封禁），
 * 给出时必须晚于服务器当前时间，否则 400。</p>
 *
 * @author order-system
 * @date 2026-10-13
 */
@Data
public class UserStatusUpdateRequest {

    /**
     * 目标状态：1 启用（解封），0 封禁。
     */
    @NotNull
    @Min(0)
    @Max(1)
    private Integer status;

    /**
     * 封禁截止时间：仅封禁时有意义，缺省表示永久封禁（banned_until 为 NULL）。
     *
     * <p>不在此处加 {@code @Future} 约束：解封携带该值必须报 400 而非校验失败，
     * 且"晚于当前时间"以服务器时间为准，必须在 Service 层统一判定。</p>
     */
    private LocalDateTime bannedUntil;
}
