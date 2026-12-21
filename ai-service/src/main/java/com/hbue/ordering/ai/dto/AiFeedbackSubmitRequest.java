package com.hbue.ordering.ai.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 提交 AI 回答反馈请求。
 *
 * <p>{@code rating} 只允许 {@code 1}（赞）或 {@code -1}（踩），具体取值在服务层再次校验；
 * {@code userId} 不接受请求体传入，统一取自已验签 JWT 的 {@code sub}。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
@Data
public class AiFeedbackSubmitRequest {

    /**
     * 对应的模型调用审计主键（来自对话响应 {@code invocationId}）。
     */
    @NotNull(message = "调用记录编号不能为空")
    @Positive(message = "调用记录编号必须为正数")
    private Long invocationId;

    /**
     * 评价结果：1 表示赞，-1 表示踩。
     */
    @NotNull(message = "评价不能为空")
    private Integer rating;

    /**
     * 可选反馈原因说明，长度不超过 500 字符。
     */
    @Size(max = 500, message = "反馈原因不能超过 500 个字符")
    private String reason;
}
