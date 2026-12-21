package com.hbue.ordering.ai.controller;

import com.hbue.ordering.ai.dto.AiKnowledgeSearchRequest;
import com.hbue.ordering.ai.dto.AiKnowledgeSearchResponse;
import com.hbue.ordering.ai.service.AiKnowledgeAdminService;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.audit.AuditCoverageExempt;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 知识库检索接口，供对话工具、帮助中心与管理端联调使用。
 *
 * <p>只读查询，任意已认证用户可调用；返回片段只用于规则说明，实时业务事实仍以各业务
 * 服务为准。POST 仅用于承载结构化请求体，语义上是只读查询，因此显式豁免管理审计。</p>
 *
 * <p>接口不接收集合名、模型或原始过滤表达式：这些由服务端配置与检索服务决定，
 * 避免调用方越权访问其它向量集合。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
@RestController
@RequestMapping("/ai/knowledge")
@Tag(name = "AI 知识库检索接口")
public class AiKnowledgeSearchController {

    /**
     * 知识库管理服务，检索能力与对话工具共用同一实现。
     */
    private final AiKnowledgeAdminService adminService;

    /**
     * 创建知识库检索控制器。
     *
     * @param adminService 知识库管理服务
     */
    public AiKnowledgeSearchController(AiKnowledgeAdminService adminService) {
        this.adminService = adminService;
    }

    /**
     * 检索启用的知识片段。
     *
     * @param request 查询词、条数与过滤条件
     * @return 命中片段与来源信息
     */
    @PostMapping("/search")
    @AuditCoverageExempt("知识库检索为只读查询，不写入管理操作审计")
    public ApiResponse<AiKnowledgeSearchResponse> search(@Valid @RequestBody AiKnowledgeSearchRequest request) {
        return ApiResponse.success(adminService.search(request));
    }
}
