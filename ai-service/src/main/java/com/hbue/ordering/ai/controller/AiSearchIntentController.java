package com.hbue.ordering.ai.controller;

import com.hbue.ordering.ai.dto.AiSearchIntentRequest;
import com.hbue.ordering.ai.dto.AiSearchIntentResponse;
import com.hbue.ordering.ai.service.AiSearchIntentService;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.audit.AuditCoverageExempt;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 搜索查询理解 HTTP 入口。
 *
 * <p>该接口只供搜索服务在学生搜索请求内部调用：调用方透传当前学生的 Authorization，
 * 本接口据此完成身份与角色校验，再把查询解析为结构化检索意图。不开放匿名访问，
 * 管理端页面也不接入该入口。</p>
 *
 * <p>语义上是只读推理，因此显式豁免写接口审计兜底；模型调用成本与失败原因仍由
 * {@code ai_invocation_log} 记录，可在管理端查看。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
@RestController
@RequestMapping("/ai/search")
@Tag(name = "AI 搜索理解")
public class AiSearchIntentController {

    /**
     * 查询理解服务。
     */
    private final AiSearchIntentService intentService;

    /**
     * 创建查询理解控制器。
     *
     * @param intentService 查询理解服务
     */
    public AiSearchIntentController(AiSearchIntentService intentService) {
        this.intentService = intentService;
    }

    /**
     * 把一句自然语言查询解析为结构化检索意图。
     *
     * <p>失败一律以业务错误码结束（场景未开启、配额不足、并发超限、模型不可用、
     * 输出不可解析），调用方据此回退到纯关键词检索，不把失败伪装成空意图。</p>
     *
     * @param request 查询内容
     * @param jwt     经资源服务器验签及注销检查的当前学生 JWT
     * @return 结构化检索意图
     */
    @PostMapping("/understand")
    @PreAuthorize("hasRole('CUSTOMER')")
    @AuditCoverageExempt("查询理解为只读推理，不写入管理操作审计")
    @Operation(summary = "解析搜索查询意图", description = "把自然语言查询解析为关键词、价格区间、口味标签与范围条件。")
    public ApiResponse<AiSearchIntentResponse> understand(@Valid @RequestBody AiSearchIntentRequest request,
                                                          @AuthenticationPrincipal Jwt jwt) {
        return ApiResponse.success(intentService.understand(userId(jwt), request.query(), request.context()));
    }

    /**
     * 从当前主体读取内部用户编号。
     *
     * @param principal 当前请求主体
     * @return 内部用户编号
     * @throws BusinessException 主体缺少内部编号时按未登录处理
     */
    private long userId(Jwt principal) {
        try {
            return Long.parseLong(principal.getSubject());
        } catch (RuntimeException exception) {
            throw new BusinessException(CommonErrorCode.UNAUTHORIZED, "登录身份无效，请重新登录");
        }
    }
}
