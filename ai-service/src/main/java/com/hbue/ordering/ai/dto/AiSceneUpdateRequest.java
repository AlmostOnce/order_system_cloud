package com.hbue.ordering.ai.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 管理端场景配置更新请求（整行更新语义）。
 *
 * <p>只允许更新已登记场景，不允许通过该接口新增场景；未知场景编码由服务层按输入
 * 错误拒绝，避免管理端写入与枚举不一致的孤立配置。</p>
 *
 * <p><b>整行更新</b>：{@code enabled} 必填；{@code timeoutMs}、{@code maxUserConcurrency}、
 * {@code sceneDailyTokens} 传 {@code null} 表示该场景沿用全局默认配置；
 * {@code thinkingEnabled} 传 {@code null} 按关闭处理。管理端页面提交前会回填当前值，
 * 因此不会意外把已有覆盖清空。</p>
 *
 * @author order-system
 * @date 2026-12-18
 */
@Data
public class AiSceneUpdateRequest {

    /**
     * true 启用、false 关闭。
     */
    @NotNull(message = "启用状态不能为空")
    private Boolean enabled;

    /**
     * 场景模型调用总超时（毫秒）；为空表示沿用 {@code ai.resilience.total-timeout-ms}。
     * 范围在服务层按全局配置再次校验。
     */
    @Min(value = 5000, message = "场景超时不能小于 5000 毫秒")
    @Max(value = 600000, message = "场景超时不能大于 600000 毫秒")
    private Integer timeoutMs;

    /**
     * 单用户在该场景的在途并发上限；为空表示沿用 {@code ai.quota.user-max-concurrency}。
     */
    @Min(value = 1, message = "场景并发上限不能小于 1")
    @Max(value = 100, message = "场景并发上限不能大于 100")
    private Integer maxUserConcurrency;

    /**
     * 单用户在该场景的每日 token 上限；为空表示沿用 {@code ai.quota.scene-daily-tokens}。
     * 上限不得大于用户每日总量，由服务层校验。
     */
    @Min(value = 1, message = "场景每日 token 上限必须为正数")
    private Long sceneDailyTokens;

    /**
     * 是否开启场景思考模式（预留，当前仅落库与展示）；为空按关闭处理。
     */
    private Boolean thinkingEnabled;
}
