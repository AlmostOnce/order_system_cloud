package com.hbue.ordering.ai.controller;

import com.hbue.ordering.ai.dto.AiKnowledgeCategoryVO;
import com.hbue.ordering.ai.dto.AiKnowledgeDocumentCreateRequest;
import com.hbue.ordering.ai.dto.AiKnowledgeDocumentPageVO;
import com.hbue.ordering.ai.dto.AiKnowledgeDocumentStatusRequest;
import com.hbue.ordering.ai.dto.AiKnowledgeDocumentUpdateRequest;
import com.hbue.ordering.ai.dto.AiKnowledgeDocumentVO;
import com.hbue.ordering.ai.dto.AiKnowledgeReindexResponse;
import com.hbue.ordering.ai.service.AiKnowledgeAdminService;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.audit.AuditCoverageExempt;
import com.hbue.ordering.common.web.audit.Audited;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端知识库接口：文档台账、索引重建、启停与删除。
 *
 * <p>类级 {@link PreAuthorize} 限定 SYSTEM_ADMIN 与 GENERAL_MANAGER：知识文档直接影响
 * 帮助中心对所有用户的回答，不向普通用户开放。写接口统一进入管理审计通道，只读查询
 * 显式豁免，避免列表刷新刷满审计流水。</p>
 *
 * <p>操作人编号严格取自已验签 JWT 的 {@code sub}，不接受请求体传入；文件键归属校验
 * 也使用同一个编号向文件服务确认。原件不经过本控制器下载，前端凭 {@code fileKey}
 * 直接调用文件服务。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
@RestController
@RequestMapping("/ai/admin/knowledge")
@Tag(name = "AI 知识库管理接口")
@PreAuthorize("hasAnyRole('SYSTEM_ADMIN','GENERAL_MANAGER')")
public class AiKnowledgeAdminController {

    /**
     * 知识库管理编排服务。
     */
    private final AiKnowledgeAdminService adminService;

    /**
     * 创建知识库管理控制器。
     *
     * @param adminService 知识库管理服务
     */
    public AiKnowledgeAdminController(AiKnowledgeAdminService adminService) {
        this.adminService = adminService;
    }

    /**
     * 分页查询知识文档。
     *
     * @param keyword 标题或文件名关键字
     * @param category 分类编码
     * @param indexStatus 索引状态
     * @param enabled 启用状态
     * @param page 页码，从 1 开始
     * @param size 每页条数
     * @return 分页结果
     */
    @GetMapping("/documents")
    @AuditCoverageExempt("知识文档只读查询，不写入管理操作审计")
    public ApiResponse<AiKnowledgeDocumentPageVO> list(
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "category", required = false) String category,
            @RequestParam(value = "indexStatus", required = false) String indexStatus,
            @RequestParam(value = "enabled", required = false) Boolean enabled,
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "size", defaultValue = "20") int size) {
        return ApiResponse.success(adminService.page(keyword, category, indexStatus, enabled, page, size));
    }

    /**
     * 查询知识文档详情。
     *
     * @param id 文档编号
     * @return 文档视图
     */
    @GetMapping("/documents/{id}")
    @AuditCoverageExempt("知识文档详情只读查询，不写入管理操作审计")
    public ApiResponse<AiKnowledgeDocumentVO> detail(@PathVariable("id") long id) {
        return ApiResponse.success(adminService.detail(id));
    }

    /**
     * 查询允许的分类白名单。
     *
     * <p>管理端下拉选项取自此接口，与服务端登记校验同源：前端只能选白名单内的值，
     * 后端也按同一份配置拒绝未知分类，避免两侧规则各写一套后对不上。</p>
     *
     * @return 分类编码与中文名称列表
     */
    @GetMapping("/categories")
    @AuditCoverageExempt("分类白名单只读查询，不写入管理操作审计")
    public ApiResponse<java.util.List<AiKnowledgeCategoryVO>> categories() {
        return ApiResponse.success(adminService.categories());
    }

    /**
     * 登记知识文档。
     *
     * @param jwt 当前管理员令牌
     * @param request 标题、分类与文件键
     * @return 新建的文档视图
     */
    @PostMapping("/documents")
    @Audited(action = "AI_KNOWLEDGE_DOC_CREATE", targetType = "AI_KNOWLEDGE_DOC")
    public ApiResponse<AiKnowledgeDocumentVO> create(@AuthenticationPrincipal Jwt jwt,
                                                     @Valid @RequestBody AiKnowledgeDocumentCreateRequest request) {
        return ApiResponse.success(adminService.create(request, operatorId(jwt)));
    }

    /**
     * 修改标题、分类或替换原件。
     *
     * @param jwt 当前管理员令牌
     * @param id 文档编号
     * @param request 版本号与新的台账字段
     * @return 更新后的文档视图
     */
    @PutMapping("/documents/{id}")
    @Audited(action = "AI_KNOWLEDGE_DOC_UPDATE", targetType = "AI_KNOWLEDGE_DOC", targetId = "#id")
    public ApiResponse<AiKnowledgeDocumentVO> update(@AuthenticationPrincipal Jwt jwt,
                                                     @PathVariable("id") long id,
                                                     @Valid @RequestBody AiKnowledgeDocumentUpdateRequest request) {
        return ApiResponse.success(adminService.update(id, request, operatorId(jwt)));
    }

    /**
     * 启用或停用文档。
     *
     * @param jwt 当前管理员令牌
     * @param id 文档编号
     * @param request 目标启用状态
     * @return 更新后的文档视图
     */
    @PostMapping("/documents/{id}/status")
    @Audited(action = "AI_KNOWLEDGE_DOC_STATUS", targetType = "AI_KNOWLEDGE_DOC", targetId = "#id")
    public ApiResponse<AiKnowledgeDocumentVO> updateStatus(@AuthenticationPrincipal Jwt jwt,
                                                           @PathVariable("id") long id,
                                                           @Valid @RequestBody AiKnowledgeDocumentStatusRequest request) {
        return ApiResponse.success(
                adminService.updateEnabled(id, Boolean.TRUE.equals(request.getEnabled()), operatorId(jwt)));
    }

    /**
     * 逻辑删除文档。
     *
     * @param jwt 当前管理员令牌
     * @param id 文档编号
     * @param deleteFile 是否同时删除文件服务中的原件，默认保留
     * @return 空成功响应
     */
    @DeleteMapping("/documents/{id}")
    @Audited(action = "AI_KNOWLEDGE_DOC_DELETE", targetType = "AI_KNOWLEDGE_DOC", targetId = "#id")
    public ApiResponse<Void> delete(@AuthenticationPrincipal Jwt jwt,
                                    @PathVariable("id") long id,
                                    @RequestParam(value = "deleteFile", defaultValue = "false") boolean deleteFile) {
        adminService.delete(id, deleteFile, operatorId(jwt));
        return ApiResponse.success(null);
    }

    /**
     * 手动重建单篇文档。
     *
     * @param id 文档编号
     * @return 本次重建结果
     */
    @PostMapping("/documents/{id}/reindex")
    @Audited(action = "AI_KNOWLEDGE_DOC_REINDEX", targetType = "AI_KNOWLEDGE_DOC", targetId = "#id")
    public ApiResponse<AiKnowledgeReindexResponse> reindex(@PathVariable("id") long id) {
        return ApiResponse.success(adminService.reindex(id));
    }

    /**
     * 手动触发批量重建。
     *
     * @param force false 只处理待处理、失败未超限与模型/结构过期的文档
     * @return 本次重建结果
     */
    @PostMapping("/reindex")
    @Audited(action = "AI_KNOWLEDGE_REINDEX_ALL", targetType = "AI_KNOWLEDGE_DOC")
    public ApiResponse<AiKnowledgeReindexResponse> reindexAll(
            @RequestParam(value = "force", defaultValue = "false") boolean force) {
        return ApiResponse.success(adminService.reindexAll(force));
    }

    /**
     * 从令牌中取内部用户编号，格式异常按未认证处理。
     *
     * @param jwt 已验签令牌
     * @return 内部用户编号
     */
    private long operatorId(Jwt jwt) {
        try {
            return Long.parseLong(jwt.getSubject());
        } catch (RuntimeException exception) {
            throw new BusinessException(CommonErrorCode.UNAUTHORIZED, "登录身份无效，请重新登录");
        }
    }
}
