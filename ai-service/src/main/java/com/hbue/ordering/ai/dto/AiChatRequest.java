package com.hbue.ordering.ai.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 助手单轮对话请求。
 *
 * <p>请求体只接收用户消息，不接收用户 ID、模型名、Prompt 或系统指令：这些都由
 * 已验证身份和服务端配置决定，客户端无法通过请求参数改变计费归属或绕过规则。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
@Data
public class AiChatRequest {

    /**
     * 用户消息正文。静态校验上限 4000 字符，最终是否放行还受
     * {@code ai.guard.max-input-chars} 约束（默认 500）。
     */
    @NotBlank(message = "消息内容不能为空")
    @Size(max = 4000, message = "消息内容过长")
    private String message;
}
