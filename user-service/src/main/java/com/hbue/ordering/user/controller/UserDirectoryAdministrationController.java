package com.hbue.ordering.user.controller;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.user.service.UserDirectoryService;
import com.hbue.ordering.user.vo.AdminUserDirectorySummaryVO;
import com.hbue.ordering.user.vo.AdminUserPageVO;
import com.hbue.ordering.user.vo.UserAccountBriefVO;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;

/**
 * 管理端账号检索接口。
 *
 * <p>两个查询共享同一路径前缀但角色边界不同，因此使用方法级 {@code @PreAuthorize}：
 * 账号目录只交给系统管理员，数据范围候选只交给餐厅经理与总经理。服务层仍会
 * 按操作者的范围快照收敛候选集合，前端隐藏入口不作为安全边界。</p>
 *
 * @author order-system
 * @date 2026-11-28
 */
@Validated
@RestController
@Tag(name = "账号目录")
@RequestMapping("/users/admin")
public class UserDirectoryAdministrationController {

    /**
     * 管理端账号检索业务服务。
     */
    private final UserDirectoryService userDirectoryService;

    /**
     * 创建管理端账号检索接口。
     *
     * @param userDirectoryService 管理端账号检索业务服务
     */
    public UserDirectoryAdministrationController(
            UserDirectoryService userDirectoryService
    ) {
        this.userDirectoryService = userDirectoryService;
    }

    /**
     * 系统管理员检索账号目录。
     *
     * @param jwt      当前登录操作者 JWT
     * @param keyword  关键词，匹配用户名、脱敏邮箱或完整用户号
     * @param userUuid 账号对外标识精确筛选，可从举报受理等页面带入
     * @param roleCode 角色编码筛选
     * @param status   状态筛选：1 启用、0 禁用
     * @param cursor   上一页返回的 nextCursor，首屏不传
     * @param size     每页条数
     * @return 游标分页的账号摘要
     */
    @GetMapping("/directory")
    @PreAuthorize("hasRole('SYSTEM_ADMIN')")
    public ApiResponse<AdminUserPageVO> directory(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(name = "keyword", required = false) String keyword,
            @RequestParam(name = "userUuid", required = false) String userUuid,
            @RequestParam(name = "roleCode", required = false) String roleCode,
            @RequestParam(name = "status", required = false) Integer status,
            @RequestParam(name = "cursor", required = false) String cursor,
            @RequestParam(name = "size", defaultValue = "20") int size
    ) {
        return ApiResponse.success(userDirectoryService.listDirectory(
                operatorId(jwt),
                keyword,
                userUuid,
                roleCode,
                status,
                cursor,
                size
        ));
    }

    /**
     * 系统管理员读取账号目录汇总。
     *
     * <p>与目录列表使用同一角色门禁，只返回聚合计数，不返回账号明细。账号页与
     * 系统管理员工作台依靠该接口展示总数、启用/封禁、管理角色、角色分布和
     * 近 7 日新增，避免前端逐页拉取目录后本地统计。</p>
     *
     * @param jwt 当前登录操作者 JWT
     * @return 账号目录汇总
     */
    @GetMapping("/directory/summary")
    @PreAuthorize("hasRole('SYSTEM_ADMIN')")
    public ApiResponse<AdminUserDirectorySummaryVO> directorySummary(
            @AuthenticationPrincipal Jwt jwt
    ) {
        return ApiResponse.success(
                userDirectoryService.summarizeDirectory(operatorId(jwt))
        );
    }

    /**
     * 业务角色检索可授予数据范围的候选账号。
     *
     * @param jwt     当前登录操作者 JWT
     * @param keyword 关键词，匹配用户名、脱敏邮箱或完整用户号
     * @param cursor  上一页返回的 nextCursor，首屏不传
     * @param size    每页条数
     * @return 游标分页的候选账号摘要
     */
    @GetMapping("/scope-candidates")
    @PreAuthorize("hasAnyRole('RESTAURANT_MANAGER','GENERAL_MANAGER')")
    public ApiResponse<AdminUserPageVO> scopeCandidates(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(name = "keyword", required = false) String keyword,
            @RequestParam(name = "cursor", required = false) String cursor,
            @RequestParam(name = "size", defaultValue = "20") int size
    ) {
        return ApiResponse.success(userDirectoryService.listScopeCandidates(
                operatorId(jwt),
                keyword,
                cursor,
                size
        ));
    }

    /**
     * 按内部用户主键批量读取账号摘要。
     *
     * <p>图片黑名单页用当前页涉及的上传者/操作者 ID 调用本接口补全姓名。
     * 只允许系统管理员：这些 ID 来自平台内容治理数据，不应开放给业务角色。
     * 参数用逗号分隔而不是重复参数，避免不同 HTTP 客户端对数组序列化方式不一致。</p>
     *
     * @param jwt 当前登录操作者 JWT
     * @param ids 逗号分隔的用户主键，可为空
     * @return 账号摘要；找不到的 ID 不会出现在结果中
     */
    @GetMapping("/accounts/brief")
    @PreAuthorize("hasRole('SYSTEM_ADMIN')")
    public ApiResponse<List<UserAccountBriefVO>> accountBrief(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(name = "ids", required = false) String ids
    ) {
        return ApiResponse.success(
                userDirectoryService.briefAccounts(operatorId(jwt), parseIds(ids))
        );
    }

    /**
     * 从已通过资源服务器校验的 JWT 中取出当前操作者 ID。
     *
     * @param jwt 当前登录操作者 JWT
     * @return 操作者用户 ID
     */
    private Long operatorId(Jwt jwt) {
        return Long.valueOf(jwt.getSubject());
    }

    /**
     * 解析逗号分隔的用户主键。
     *
     * <p>空片段直接跳过；非数字片段按参数错误拒绝，避免「一半有效一半无效」
     * 静默少返回导致页面显示错误的空姓名。</p>
     *
     * @param ids 逗号分隔的用户主键
     * @return 用户主键列表；参数为空时返回空列表
     */
    private List<Long> parseIds(String ids) {
        List<Long> parsed = new ArrayList<>();
        if (ids == null || ids.isBlank()) {
            return parsed;
        }
        String[] segments = ids.split(",");
        for (String segment : segments) {
            String trimmed = segment.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            try {
                parsed.add(Long.valueOf(trimmed));
            } catch (NumberFormatException exception) {
                throw new BusinessException(
                        CommonErrorCode.BAD_REQUEST,
                        "账号标识不合法"
                );
            }
        }
        return parsed;
    }
}
