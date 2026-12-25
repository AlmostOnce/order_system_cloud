package com.hbue.ordering.ai.controller;

import com.hbue.ordering.ai.dto.AiTicketDraftRequest;
import com.hbue.ordering.ai.dto.AiTicketDraftResponse;
import com.hbue.ordering.ai.dto.AiTicketIndexRequest;
import com.hbue.ordering.ai.dto.AiTicketIndexResponse;
import com.hbue.ordering.ai.dto.AiTicketSimilarItem;
import com.hbue.ordering.ai.dto.AiTicketSimilarRequest;
import com.hbue.ordering.ai.service.AiTicketService;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.audit.AuditCoverageExempt;
import com.hbue.ordering.common.web.security.InternalScopeTokenVerifier;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 工单 AI 内部接口，仅供 support-service 服务间调用。
 *
 * <p>安全模型与 notification/support 的内部接口一致：路径放在 {@code /internal/**} 下，
 * 网关只路由 {@code /api/**}，外部无法经网关访问本前缀；Spring Security 对该前缀放行匿名认证，
 * 由每个方法显式调用 {@link InternalScopeTokenVerifier#verify(String)} 校验共享密钥
 * （未配置或不匹配返回 401）。方法不接收用户 JWT，因此{@code 处理人权限与餐厅范围}
 * 一律由 support-service 在调用前后保证。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
@RestController
@RequestMapping("/internal/ai/tickets")
@Tag(name = "内部工单 AI 接口")
public class AiTicketInternalController {

    /** 工单 AI 服务。 */
    private final AiTicketService ticketService;

    /** 内部共享密钥校验器。 */
    private final InternalScopeTokenVerifier tokenVerifier;

    /**
     * 创建内部工单 AI 控制器。
     */
    public AiTicketInternalController(AiTicketService ticketService,
                                      InternalScopeTokenVerifier tokenVerifier) {
        this.ticketService = ticketService;
        this.tokenVerifier = tokenVerifier;
    }

    /**
     * 幂等同步单条工单向量索引。
     */
    @PostMapping("/index")
    @AuditCoverageExempt("服务间内部调用，向量同步账本由 ai_vector_document 记录")
    public ApiResponse<AiTicketIndexResponse> index(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @Valid @RequestBody AiTicketIndexRequest request) {
        tokenVerifier.verify(token);
        return ApiResponse.success(ticketService.indexTicket(request));
    }

    /**
     * 召回相似工单候选（未做餐厅权限过滤，调用方必须回库复核范围）。
     */
    @PostMapping("/similar")
    @AuditCoverageExempt("只读向量检索，不修改业务数据")
    public ApiResponse<List<AiTicketSimilarItem>> similar(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @Valid @RequestBody AiTicketSimilarRequest request) {
        tokenVerifier.verify(token);
        return ApiResponse.success(ticketService.similarTickets(request));
    }

    /**
     * 删除指定工单的向量与登记（注销清理等场景使用）。
     */
    @PostMapping("/delete")
    @AuditCoverageExempt("服务间内部清理调用，由调用方业务审计与日志记录来源")
    public ApiResponse<Integer> delete(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @RequestBody List<String> ticketIds) {
        tokenVerifier.verify(token);
        return ApiResponse.success(ticketService.deleteTickets(ticketIds));
    }

    /**
     * 生成建议分类与回复草稿（只返回文本，不写工单、不发学生）。
     */
    @PostMapping("/draft")
    @AuditCoverageExempt("模型调用已由 ai_invocation_log 记录；草稿落库与采纳由 support-service 审计")
    public ApiResponse<AiTicketDraftResponse> draft(
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @Valid @RequestBody AiTicketDraftRequest request) {
        tokenVerifier.verify(token);
        return ApiResponse.success(ticketService.generateDraft(request));
    }
}
