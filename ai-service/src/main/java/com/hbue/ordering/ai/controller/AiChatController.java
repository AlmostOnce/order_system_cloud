package com.hbue.ordering.ai.controller;

import com.hbue.ordering.ai.dto.AiChatRequest;
import com.hbue.ordering.ai.dto.AiChatResponse;
import com.hbue.ordering.ai.service.AiChatService;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.audit.AuditCoverageExempt;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * AI 助手基础对话 HTTP 入口。
 *
 * <p>当前只有已认证用户可调用的单轮对话接口，用户身份只从已验证 JWT 的 subject
 * 取得；该 subject 在安全解码器里已解析为内部用户编号。请求体不能指定用户 ID、
 * 模型或 Prompt，因此无法借请求参数使用别人的配额或改变系统指令。</p>
 *
 * <p>对话接口在业务上是“产生一次模型调用”而不是“修改业务数据”，不写入管理操作
 * 审计，避免每次聊天把管理审计流水刷满；它的调用事实由 {@code ai_invocation_log}
 * 记录。因此这里使用 {@link AuditCoverageExempt} 明确告知审计兜底切面不要补记。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
@RestController
@RequestMapping("/ai")
@Tag(name = "AI 接口")
public class AiChatController {

    /**
     * AI 对话基础服务。
     */
    private final AiChatService aiChatService;

    /**
     * 创建 AI 对话控制器。
     *
     * @param aiChatService AI 对话基础服务
     */
    public AiChatController(AiChatService aiChatService) {
        this.aiChatService = aiChatService;
    }

    /**
     * 以当前登录用户身份发起一次助手单轮对话。
     *
     * @param jwt     已通过资源服务器校验的用户令牌
     * @param request 用户消息
     * @return 模型回答与调用元数据
     * @throws BusinessException 输入非法、配额不足或模型不可用时由全局异常处理器转换为统一响应
     */
    @PostMapping("/chat")
    @AuditCoverageExempt("AI 调用由 ai_invocation_log 记录，不进入管理操作审计")
    public ApiResponse<AiChatResponse> chat(@AuthenticationPrincipal Jwt jwt,
                                            @Valid @RequestBody AiChatRequest request) {
        // subject 在 JwtUserIdentity 中已替换为内部用户编号；解析失败说明认证主体异常，按未认证处理。
        long userId;
        try {
            userId = Long.parseLong(jwt.getSubject());
        } catch (RuntimeException exception) {
            throw new BusinessException(CommonErrorCode.UNAUTHORIZED, "登录身份无效，请重新登录");
        }
        return ApiResponse.success(aiChatService.chat(
                userId, request.getMessage(), request.getConversationId(), request.getScene()));
    }
}
