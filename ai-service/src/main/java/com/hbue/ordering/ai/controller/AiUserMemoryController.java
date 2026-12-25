package com.hbue.ordering.ai.controller;

import com.hbue.ordering.ai.dto.AiUserMemoryCreateRequest;
import com.hbue.ordering.ai.dto.AiUserMemoryVO;
import com.hbue.ordering.ai.service.AiUserMemoryService;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.audit.AuditCoverageExempt;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 学生长期偏好记忆控制入口（L3-C4：先可控、再入模）。
 *
 * <p>所有接口只面向 CUSTOMER，用户编号一律从已验签 JWT 解析，请求体不包含也不接受
 * userId；查看列表、删除单条、清空全部不要求功能开启或白名单命中，保证用户随时能看到
 * 并抹掉历史遗留数据；写入接口按白名单灰度开放。</p>
 *
 * @author order-system
 * @date 2026-12-25
 */
@RestController
@RequestMapping("/ai/memory")
@Tag(name = "AI 长期记忆接口")
public class AiUserMemoryController {

    /** 长期记忆服务。 */
    private final AiUserMemoryService memoryService;

    /**
     * 创建长期记忆控制控制器。
     *
     * @param memoryService 长期记忆服务
     */
    public AiUserMemoryController(AiUserMemoryService memoryService) {
        this.memoryService = memoryService;
    }

    /**
     * 查看当前用户已保存的长期偏好记忆列表（统一永久保存）。
     *
     * @param principal 当前登录主体
     * @return 记忆条目列表
     */
    @GetMapping
    @PreAuthorize("hasRole('CUSTOMER')")
    @AuditCoverageExempt("用户查看本人长期记忆列表属于只读操作，不进入管理操作审计")
    public ApiResponse<List<AiUserMemoryVO>> list(@AuthenticationPrincipal Jwt principal) {
        return ApiResponse.success(memoryService.list(userId(principal)));
    }

    /**
     * 用户主动显式写入一条长期偏好（例如在记忆设置页确认「不吃香菜」）。
     *
     * @param principal 当前登录主体
     * @param request   记忆正文
     * @return 写入后的记忆条目
     */
    @PostMapping
    @PreAuthorize("hasRole('CUSTOMER')")
    @AuditCoverageExempt("用户本人长期记忆写入由 ai_user_memory 台账记录来源与时间")
    public ApiResponse<AiUserMemoryVO> create(@AuthenticationPrincipal Jwt principal,
                                              @Valid @RequestBody AiUserMemoryCreateRequest request) {
        return ApiResponse.success(memoryService.remember(
                userId(principal), request.content(), AiUserMemoryService.SOURCE_USER_STATEMENT));
    }

    /**
     * 助手在对话中追问后用户确认写入（「要帮你记住不吃辣吗？」→「好」）的确认入口。
     *
     * <p>与直接写入的唯一区别是来源记为 BUSINESS_CONFIRMED，便于审计区分；同样只接受
     * 显式请求，禁止模型自动推断来源写入。</p>
     *
     * @param principal 当前登录主体
     * @param request   已确认的记忆正文
     * @return 写入后的记忆条目
     */
    @PostMapping("/confirm")
    @PreAuthorize("hasRole('CUSTOMER')")
    @AuditCoverageExempt("用户确认长期记忆写入由 ai_user_memory 台账记录来源与时间")
    public ApiResponse<AiUserMemoryVO> confirm(@AuthenticationPrincipal Jwt principal,
                                               @Valid @RequestBody AiUserMemoryCreateRequest request) {
        return ApiResponse.success(memoryService.remember(
                userId(principal), request.content(), AiUserMemoryService.SOURCE_BUSINESS_CONFIRMED));
    }

    /**
     * 删除当前用户的一条长期记忆（先删向量再删台账）。
     *
     * @param principal 当前登录主体
     * @param id        记忆主键
     * @return 空成功响应
     */
    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('CUSTOMER')")
    @AuditCoverageExempt("用户删除本人长期记忆由台账删除记录承载")
    public ApiResponse<Void> deleteOne(@AuthenticationPrincipal Jwt principal,
                                       @PathVariable("id") Long id) {
        memoryService.deleteOne(userId(principal), id == null ? 0L : id);
        return ApiResponse.success(null);
    }

    /**
     * 清空当前用户的全部长期记忆（先删全部向量再删台账）。
     *
     * @param principal 当前登录主体
     * @return 删除的台账行数
     */
    @DeleteMapping
    @PreAuthorize("hasRole('CUSTOMER')")
    @AuditCoverageExempt("用户清空本人长期记忆由台账删除记录承载")
    public ApiResponse<Integer> clearAll(@AuthenticationPrincipal Jwt principal) {
        return ApiResponse.success(memoryService.clearAll(userId(principal)));
    }

    /**
     * 从当前主体读取内部用户编号，解析失败按未登录处理。
     *
     * @param principal 当前请求主体
     * @return 内部用户编号
     */
    private long userId(Jwt principal) {
        try {
            return Long.parseLong(principal.getSubject());
        } catch (RuntimeException exception) {
            throw new BusinessException(CommonErrorCode.UNAUTHORIZED, "登录身份无效，请重新登录");
        }
    }
}
