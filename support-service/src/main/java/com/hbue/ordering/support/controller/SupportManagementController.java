package com.hbue.ordering.support.controller;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.audit.AuditCoverageExempt;
import com.hbue.ordering.common.web.audit.Audited;
import com.hbue.ordering.support.dto.SupportCloseRequest;
import com.hbue.ordering.support.dto.SupportInternalNoteRequest;
import com.hbue.ordering.support.dto.SupportReplyRequest;
import com.hbue.ordering.support.service.SupportActor;
import com.hbue.ordering.support.service.SupportManagementService;
import com.hbue.ordering.support.support.SupportRole;
import com.hbue.ordering.support.vo.SupportManagementPageVO;
import com.hbue.ordering.support.vo.SupportManagementSummaryVO;
import com.hbue.ordering.support.vo.SupportManagementTicketVO;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashSet;
import java.util.Set;

/**
 * 管理端反馈工单接口。
 *
 * <p>接待经理、总经理和系统管理员使用。角色注解只限制接口入口，Service 还会
 * 在每次操作前读取数据范围并校验工单类型与餐厅归属；前端不展示越权入口不代表
 * 后端可以省略校验。</p>
 *
 * @author order-system
 * @date 2026-11-23
 */
@RestController
@Tag(name = "管理端反馈接口")
@RequestMapping("/support/management/tickets")
@PreAuthorize(SupportRole.MANAGEMENT_ACCESS)
public class SupportManagementController {

    /**
     * 管理端反馈业务服务。
     */
    private final SupportManagementService managementService;

    /** 工单 AI 辅助服务（相似检索、草稿生成与补索引；全部在内部复核操作者数据范围）。 */
    private final com.hbue.ordering.support.service.SupportTicketAiService ticketAiService;

    /**
     * 创建管理端反馈接口控制器。
     *
     * @param managementService 管理端反馈业务服务
     * @param ticketAiService   工单 AI 辅助服务
     */
    public SupportManagementController(SupportManagementService managementService,
                                       com.hbue.ordering.support.service.SupportTicketAiService ticketAiService) {
        this.managementService = managementService;
        this.ticketAiService = ticketAiService;
    }

    /**
     * 查询管理端工单队列。
     *
     * @param jwt      已认证员工身份
     * @param auth     当前认证信息，用于提取角色
     * @param status   状态筛选，可空
     * @param type     类型筛选，可空
     * @param windowId 窗口筛选，可空
     * @param cursor   游标，可空
     * @param limit    每页条数
     * @return 管理端分页结果
     */
    @GetMapping
    public ApiResponse<SupportManagementPageVO> list(
            @AuthenticationPrincipal Jwt jwt,
            Authentication auth,
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "type", required = false) String type,
            @RequestParam(name = "windowId", required = false) Long windowId,
            @RequestParam(name = "cursor", required = false) String cursor,
            @RequestParam(name = "limit", defaultValue = "20") int limit) {
        return ApiResponse.success(managementService.page(
                actor(jwt, auth), status, type, windowId, cursor, limit));
    }

    /**
     * 统计管理端工单待办数量。
     *
     * <p>与队列列表共用角色与数据范围规则，只返回聚合计数，不返回工单内容。
     * 系统管理员只统计软件工单，餐厅经理只统计授权餐厅的用餐工单，总经理
     * 持有全平台范围时统计两类工单。</p>
     *
     * @param jwt  已认证员工身份
     * @param auth 当前认证信息，用于提取角色
     * @return 待受理、处理中、已关闭计数
     */
    @GetMapping("/summary")
    public ApiResponse<SupportManagementSummaryVO> summary(
            @AuthenticationPrincipal Jwt jwt,
            Authentication auth) {
        return ApiResponse.success(managementService.summary(actor(jwt, auth)));
    }

    /**
     * 查询管理端工单详情。
     *
     * @param jwt      已认证员工身份
     * @param auth     当前认证信息
     * @param ticketId 公开工单标识
     * @return 含内部备注的工单详情
     */
    @GetMapping("/{ticketId}")
    public ApiResponse<SupportManagementTicketVO> detail(
            @AuthenticationPrincipal Jwt jwt,
            Authentication auth,
            @PathVariable("ticketId") String ticketId) {
        return ApiResponse.success(managementService.detail(actor(jwt, auth), ticketId));
    }

    /**
     * 受理工单。
     *
     * @param jwt      已认证员工身份
     * @param auth     当前认证信息
     * @param ticketId 公开工单标识
     * @return 受理后的工单详情
     */
    @PostMapping("/{ticketId}/accept")
    @Audited(action = "TICKET_ACCEPT", targetType = "TICKET", targetId = "#ticketId")
    public ApiResponse<SupportManagementTicketVO> accept(
            @AuthenticationPrincipal Jwt jwt,
            Authentication auth,
            @PathVariable("ticketId") String ticketId) {
        return ApiResponse.success(managementService.accept(actor(jwt, auth), ticketId));
    }

    /**
     * 公开回复学生。
     *
     * @param jwt      已认证员工身份
     * @param auth     当前认证信息
     * @param ticketId 公开工单标识
     * @param request  回复内容
     * @return 回复后的工单详情
     */
    @PostMapping("/{ticketId}/reply")
    @Audited(action = "TICKET_REPLY", targetType = "TICKET", targetId = "#ticketId")
    public ApiResponse<SupportManagementTicketVO> reply(
            @AuthenticationPrincipal Jwt jwt,
            Authentication auth,
            @PathVariable("ticketId") String ticketId,
            @RequestBody @Valid SupportReplyRequest request) {
        return ApiResponse.success(managementService.reply(actor(jwt, auth), ticketId, request));
    }

    /**
     * 人工确认修改工单分类（包括采纳 AI 建议分类）。
     *
     * @param jwt      已认证员工身份
     * @param auth     当前认证信息
     * @param ticketId 公开工单标识
     * @param request  目标分类编码
     * @return 修改后的工单详情
     */
    @PostMapping("/{ticketId}/category")
    @Audited(action = "TICKET_CATEGORY_UPDATE", targetType = "TICKET", targetId = "#ticketId")
    public ApiResponse<SupportManagementTicketVO> updateCategory(
            @AuthenticationPrincipal Jwt jwt,
            Authentication auth,
            @PathVariable("ticketId") String ticketId,
            @RequestBody @Valid com.hbue.ordering.support.dto.SupportCategoryUpdateRequest request) {
        return ApiResponse.success(managementService.updateCategory(actor(jwt, auth), ticketId, request));
    }

    /**
     * 检索当前操作者数据范围内、与目标工单相似的历史工单。
     *
     * <p>纯只读向量参考，不修改工单状态或分类。</p>
     */
    @GetMapping("/{ticketId}/similar")
    @AuditCoverageExempt("只读相似工单检索，不修改业务数据")
    public ApiResponse<java.util.List<com.hbue.ordering.support.vo.SimilarTicketVO>> similarTickets(
            @AuthenticationPrincipal Jwt jwt,
            Authentication auth,
            @PathVariable("ticketId") String ticketId,
            @RequestParam(name = "topK", required = false) Integer topK) {
        return ApiResponse.success(ticketAiService.similarTickets(actor(jwt, auth), ticketId, topK));
    }

    /**
     * 读取当前工单已保存的 AI 回复草稿（未生成过返回 data=null）。
     */
    @GetMapping("/{ticketId}/ai-draft")
    @AuditCoverageExempt("只读草稿查询，不修改业务数据")
    public ApiResponse<com.hbue.ordering.support.vo.TicketAiDraftVO> getAiDraft(
            @AuthenticationPrincipal Jwt jwt,
            Authentication auth,
            @PathVariable("ticketId") String ticketId) {
        return ApiResponse.success(ticketAiService.getDraft(actor(jwt, auth), ticketId));
    }

    /**
     * 生成或强制重新生成 AI 回复草稿与建议分类。
     *
     * <p>只写入草稿表并返回草稿正文，绝不向学生发送回复；发送必须经处理人确认后调用
     * 既有的 {@code POST /{ticketId}/reply}。</p>
     */
    @PostMapping("/{ticketId}/ai-draft")
    @Audited(action = "TICKET_AI_DRAFT", targetType = "TICKET", targetId = "#ticketId")
    public ApiResponse<com.hbue.ordering.support.vo.TicketAiDraftVO> generateAiDraft(
            @AuthenticationPrincipal Jwt jwt,
            Authentication auth,
            @PathVariable("ticketId") String ticketId,
            @RequestParam(name = "force", defaultValue = "false") boolean force) {
        return ApiResponse.success(ticketAiService.generateDraft(actor(jwt, auth), ticketId, force));
    }

    /**
     * 分批补齐存量工单向量索引（仅系统管理员或总经理）。
     */
    @PostMapping("/ai-index/backfill")
    @PreAuthorize("hasAnyRole('SYSTEM_ADMIN','GENERAL_MANAGER')")
    @Audited(action = "TICKET_AI_INDEX_BACKFILL", targetType = "TICKET", targetId = "backfill")
    public ApiResponse<com.hbue.ordering.support.vo.TicketIndexBackfillVO> backfillIndex(
            @AuthenticationPrincipal Jwt jwt,
            Authentication auth,
            @RequestParam(name = "beforeId", required = false) Long beforeId,
            @RequestParam(name = "limit", required = false) Integer limit) {
        return ApiResponse.success(ticketAiService.backfillIndex(actor(jwt, auth), beforeId, limit));
    }

    /**
     * 添加内部备注。
     *
     * @param jwt      已认证员工身份
     * @param auth     当前认证信息
     * @param ticketId 公开工单标识
     * @param request  备注内容
     * @return 添加后的工单详情
     */
    @PostMapping("/{ticketId}/notes")
    @Audited(action = "TICKET_NOTE_ADD", targetType = "TICKET", targetId = "#ticketId")
    public ApiResponse<SupportManagementTicketVO> addInternalNote(
            @AuthenticationPrincipal Jwt jwt,
            Authentication auth,
            @PathVariable("ticketId") String ticketId,
            @RequestBody @Valid SupportInternalNoteRequest request) {
        return ApiResponse.success(managementService.addInternalNote(actor(jwt, auth), ticketId, request));
    }

    /**
     * 关闭工单。
     *
     * @param jwt      已认证员工身份
     * @param auth     当前认证信息
     * @param ticketId 公开工单标识
     * @param request  关闭原因，可空
     * @return 关闭后的工单详情
     */
    @PostMapping("/{ticketId}/close")
    @Audited(action = "TICKET_CLOSE", targetType = "TICKET", targetId = "#ticketId")
    public ApiResponse<SupportManagementTicketVO> close(
            @AuthenticationPrincipal Jwt jwt,
            Authentication auth,
            @PathVariable("ticketId") String ticketId,
            @RequestBody(required = false) SupportCloseRequest request) {
        return ApiResponse.success(managementService.close(actor(jwt, auth), ticketId, request));
    }

    /**
     * 从 JWT 与认证信息构造操作者快照。
     *
     * @param jwt  已认证员工身份
     * @param auth 当前认证信息
     * @return 操作者快照
     */
    private SupportActor actor(Jwt jwt, Authentication auth) {
        Set<String> roles = new HashSet<>();
        for (GrantedAuthority authority : auth.getAuthorities()) {
            String value = authority.getAuthority();
            roles.add(value.startsWith("ROLE_") ? value.substring("ROLE_".length()) : value);
        }
        return new SupportActor(Long.valueOf(jwt.getSubject()), Set.copyOf(roles), null);
    }
}
