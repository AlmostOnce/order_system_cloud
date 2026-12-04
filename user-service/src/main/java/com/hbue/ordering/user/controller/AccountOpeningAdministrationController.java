package com.hbue.ordering.user.controller;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.audit.AuditCoverageExempt;
import com.hbue.ordering.user.dto.request.CreateAdminAccountRequest;
import com.hbue.ordering.user.service.AccountActivationService;
import com.hbue.ordering.user.service.UserService;
import com.hbue.ordering.user.vo.AdminAccountCreateResultVO;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端开通邀请账号接口。
 *
 * <p>补上「初始账号只有引导脚本、没有管理入口」的缺口。边界与批量导入一致：
 * 只对系统管理员开放；不代设密码、不授予数据范围、不创建学生账号。账号创建后
 * 由 {@link AccountActivationService} 签发一次性开通链接并返回给管理端展示，
 * 管理员复制转交；被邀请人打开链接自行设置密码完成激活。链接 72 小时有效、
 * 仅可使用一次，重新生成即作废旧链接。按产品要求不发送邮件。</p>
 *
 * <p>创建与重新生成都写审计（分别由用户服务与激活服务记录），控制器本身不再重复记账。
 * 链接生成失败（如激活页地址未配置）不回滚账号创建：返回的 {@code inviteLink}
 * 为 null，管理员可在结果态重新生成，避免「建号失败、重试又提示邮箱已占用」的反复。</p>
 *
 * @author order-system
 * @date 2026-12-04
 */
@RestController
@RequestMapping("/users/admin/accounts")
@PreAuthorize("hasRole('SYSTEM_ADMIN')")
@Tag(name = "账号开通")
public class AccountOpeningAdministrationController {

    private static final Logger log =
            LoggerFactory.getLogger(AccountOpeningAdministrationController.class);

    private final UserService userService;
    private final AccountActivationService activationService;

    public AccountOpeningAdministrationController(UserService userService,
                                                  AccountActivationService activationService) {
        this.userService = userService;
        this.activationService = activationService;
    }

    /**
     * 开通一个运营账号并生成开通链接。
     *
     * <p>流程：创建「启用但邮箱未验证」的账号 → 签发一次性链接 → 返回结果。
     * 若链接生成失败，账号仍然保留，响应里的 {@code inviteLink=null}
     * 提示管理员使用重发接口，而不是让管理员误以为账号没有创建。</p>
     *
     * @param jwt     当前登录操作者 JWT
     * @param request 用户名、邮箱与角色
     * @return 开通结果，含可复制的开通链接
     */
    @AuditCoverageExempt("UserServiceImpl 已记 ACCOUNT_CREATE")
    @PostMapping
    public ApiResponse<AdminAccountCreateResultVO> create(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody CreateAdminAccountRequest request) {
        AdminAccountCreateResultVO created =
                userService.createInvitedAccount(operatorId(jwt), request);
        String inviteLink = null;
        try {
            inviteLink = activationService.createInviteLink(created.email());
        } catch (RuntimeException error) {
            // 链接生成失败（如激活页地址未配置）不撤销账号：管理员可在结果态重新生成。
            // 日志只记异常摘要，不输出邮箱与链接凭据。
            log.warn("开通账号后链接生成失败：userUuid={}, reason={}",
                    created.userUuid(), error.getMessage());
        }
        return ApiResponse.success(new AdminAccountCreateResultVO(
                created.userUuid(),
                created.userNo(),
                created.username(),
                created.roleCode(),
                created.email(),
                inviteLink
        ));
    }

    /**
     * 重新生成开通链接。
     *
     * <p>只对「启用、未删除、邮箱未验证」的账号生效；已激活账号返回 404，
     * 避免把正常账号的密码重置流程混进来。新链接生成成功后旧链接立即作废，
     * 链接同样只返回给管理端，不发送邮件。</p>
     *
     * @param jwt      当前登录操作者 JWT
     * @param userUuid 目标用户对外标识
     * @return 新的一次性开通链接
     */
    @AuditCoverageExempt("AccountActivationServiceImpl 已记 ACCOUNT_ACTIVATION_RESEND")
    @PostMapping("/{userUuid}/activation/resend")
    public ApiResponse<String> resendActivation(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("userUuid") String userUuid) {
        Long targetUserId = userService.resolvePublicUserId(userUuid);
        return ApiResponse.success(activationService.resendInviteLink(operatorId(jwt), targetUserId));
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
}
