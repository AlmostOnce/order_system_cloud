package com.hbue.ordering.ai.controller;

import com.hbue.ordering.ai.dto.AiPromptCreateRequest;
import com.hbue.ordering.ai.dto.AiPromptTemplateVO;
import com.hbue.ordering.ai.dto.AiSceneConfigVO;
import com.hbue.ordering.ai.dto.AiSceneUpdateRequest;
import com.hbue.ordering.ai.service.AiAdminConfigService;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.audit.AuditCoverageExempt;
import com.hbue.ordering.common.web.audit.Audited;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * AI 管理端配置接口：场景配置与 Prompt 版本管理。
 *
 * <p>类级 {@link PreAuthorize} 限定 SYSTEM_ADMIN：Prompt 与场景配置影响所有用户的
 * 模型行为，不向餐厅经理或普通店员开放。读接口不写管理审计，写接口统一进入审计
 * 通道；接口层不做任何业务校验，场景枚举与版本规则由服务层负责。</p>
 *
 * <p>本控制器不提供删除能力：历史版本保留用于回溯，旧 ACTIVE 由启用新版本时自动
 * 归档，避免误删导致无法回滚。</p>
 *
 * @author order-system
 * @date 2026-12-18
 */
@RestController
@RequestMapping("/ai/admin")
@Tag(name = "AI 管理接口")
@PreAuthorize("hasRole('SYSTEM_ADMIN')")
public class AiAdminConfigController {

    /**
     * 管理端配置服务。
     */
    private final AiAdminConfigService adminConfigService;

    /**
     * 创建管理端配置控制器。
     *
     * @param adminConfigService 管理端配置服务
     */
    public AiAdminConfigController(AiAdminConfigService adminConfigService) {
        this.adminConfigService = adminConfigService;
    }

    /**
     * 查询全部场景配置。
     *
     * @return 场景配置列表
     */
    @GetMapping("/scenes")
    @AuditCoverageExempt("场景配置只读查询，不写入管理操作审计")
    public ApiResponse<List<AiSceneConfigVO>> listScenes() {
        return ApiResponse.success(adminConfigService.listScenes());
    }

    /**
     * 更新场景配置：启停状态与场景级运行参数（超时、并发、每日配额、思考开关）。
     *
     * @param sceneCode 场景编码
     * @param request   场景配置更新请求（整行更新，数值参数为空表示沿用全局默认）
     * @return 更新后的场景配置
     */
    @PutMapping("/scenes/{sceneCode}")
    @Audited(action = "AI_SCENE_UPDATE", targetType = "AI_SCENE")
    public ApiResponse<AiSceneConfigVO> updateScene(
            @PathVariable("sceneCode") String sceneCode,
            @Valid @RequestBody AiSceneUpdateRequest request) {
        return ApiResponse.success(adminConfigService.updateScene(sceneCode, request));
    }

    /**
     * 查询 Prompt 版本列表。
     *
     * @param sceneCode 场景编码，可为空表示全部
     * @return 版本列表
     */
    @GetMapping("/prompts")
    @AuditCoverageExempt("Prompt 版本只读查询，不写入管理操作审计")
    public ApiResponse<List<AiPromptTemplateVO>> listPrompts(
            @RequestParam(value = "sceneCode", required = false) String sceneCode) {
        return ApiResponse.success(adminConfigService.listPrompts(sceneCode));
    }

    /**
     * 新建一个 DRAFT 状态的 Prompt 版本。
     *
     * @param request 新建请求
     * @return 新建的版本
     */
    @PostMapping("/prompts")
    @Audited(action = "AI_PROMPT_CREATE", targetType = "AI_PROMPT")
    public ApiResponse<AiPromptTemplateVO> createPrompt(
            @Valid @RequestBody AiPromptCreateRequest request) {
        return ApiResponse.success(adminConfigService.createPrompt(request));
    }

    /**
     * 启用指定 Prompt 版本。
     *
     * @param id 版本主键
     * @return 启用后的版本
     */
    @PostMapping("/prompts/{id}/activate")
    @Audited(action = "AI_PROMPT_ACTIVATE", targetType = "AI_PROMPT")
    public ApiResponse<AiPromptTemplateVO> activatePrompt(@PathVariable("id") long id) {
        return ApiResponse.success(adminConfigService.activatePrompt(id));
    }
}
