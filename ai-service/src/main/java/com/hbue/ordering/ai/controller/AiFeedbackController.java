package com.hbue.ordering.ai.controller;

import com.hbue.ordering.ai.dto.AiFeedbackSubmitRequest;
import com.hbue.ordering.ai.dto.AiFeedbackVO;
import com.hbue.ordering.ai.service.AiFeedbackService;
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
 * AI 回答用户反馈入口。
 *
 * <p>仅允许已登录用户对本人发起且已成功的 AI 调用提交赞/踩评价；用户身份严格取自
 * 已验签 JWT 的 {@code sub}。反馈记录本身落 {@code ai_db.ai_feedback}，属于用户侧
 * 质量反馈而非管理写操作，因此显式豁免管理操作审计。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
@RestController
@RequestMapping("/ai")
@Tag(name = "AI 反馈接口")
public class AiFeedbackController {

    /**
     * 反馈业务服务。
     */
    private final AiFeedbackService feedbackService;

    /**
     * 创建反馈控制器。
     *
     * @param feedbackService 反馈业务服务
     */
    public AiFeedbackController(AiFeedbackService feedbackService) {
        this.feedbackService = feedbackService;
    }

    /**
     * 提交或更新本人某次 AI 回答的赞/踩反馈。
     *
     * @param jwt     已通过资源服务器校验的用户令牌
     * @param request 反馈请求体
     * @return 最新保存的反馈记录
     */
    @PostMapping("/feedback")
    @AuditCoverageExempt("用户侧回答评价写入 ai_feedback 表，不进入管理操作审计")
    public ApiResponse<AiFeedbackVO> submit(@AuthenticationPrincipal Jwt jwt,
                                            @Valid @RequestBody AiFeedbackSubmitRequest request) {
        long userId;
        try {
            userId = Long.parseLong(jwt.getSubject());
        } catch (RuntimeException exception) {
            throw new BusinessException(CommonErrorCode.UNAUTHORIZED, "登录身份无效，请重新登录");
        }
        return ApiResponse.success(feedbackService.submit(userId, request));
    }
}
