package com.hbue.ordering.user.controller;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.audit.Audited;
import com.hbue.ordering.user.service.AccountDeletionService;
import com.hbue.ordering.user.service.UserService;
import com.hbue.ordering.user.vo.AccountDeletionSubmitVO;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理员代为注销账号接口。
 *
 * <p>用于账号持有人无法自行操作注销（无法登录、无法完成邮箱验证、需要人工协助）的场景。
 * 与本人注销复用同一套状态机：提交后进入 72 小时冷静期，期间可以撤销，到期重新核对
 * 订单、退款、工单与余额后匿名化。差别只有两点：不要求邮箱验证码（管理员身份即授权），
 * 以及多一道“不能注销自己”和“不能注销最后一个启用的系统管理员”的硬约束。</p>
 *
 * <p>两条接口都写审计，记录操作者、目标账号与结果，便于追溯是谁在何时发起了注销或撤销。
 * 目标账号通过 {@code userUuid} 定位，内部主键不出现在 URL 中。</p>
 *
 * @author order-system
 * @date 2026-12-04
 */
@Validated
@RestController
@Tag(name = "账号注销管理")
@RequestMapping("/users/admin/accounts")
@PreAuthorize("hasRole('SYSTEM_ADMIN')")
public class AccountDeletionAdministrationController {

    /**
     * 账号注销业务服务。
     */
    private final AccountDeletionService accountDeletionService;

    /**
     * 用户业务服务：负责把对外标识解析为内部用户 ID。
     */
    private final UserService userService;

    /**
     * 创建管理员注销接口。
     *
     * @param accountDeletionService 账号注销业务服务
     * @param userService            用户业务服务
     */
    public AccountDeletionAdministrationController(AccountDeletionService accountDeletionService,
                                                   UserService userService) {
        this.accountDeletionService = accountDeletionService;
        this.userService = userService;
    }

    /**
     * 管理员发起注销。
     *
     * <p>只接受启用状态的账号；封禁账号需先解封。重复发起时返回原生效时间，
     * 不会重置冷静期。阻断项、余额上限与最后一个管理员保护均由服务层在事务内校验，
     * 违反时返回 409。</p>
     *
     * @param jwt      当前登录操作者 JWT
     * @param userUuid 目标账号对外标识
     * @return 注销生效时间
     */
    @Audited(action = "ACCOUNT_DELETION_ADMIN_INITIATE", targetType = "USER",
            targetId = "#userUuid", snapshot = false)
    @PostMapping("/{userUuid}/deletion")
    public ApiResponse<AccountDeletionSubmitVO> initiate(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("userUuid") String userUuid) {
        Long targetUserId = userService.resolvePublicUserId(userUuid);
        return ApiResponse.success(
                accountDeletionService.initiateByAdmin(operatorId(jwt), targetUserId));
    }

    /**
     * 管理员撤销待生效的注销申请。
     *
     * <p>没有待生效申请时按幂等成功返回；注销已生效则返回 409，由管理端提示已完成。
     * 撤销只清空注销字段，不改变账号状态与凭据版本。</p>
     *
     * @param jwt      当前登录操作者 JWT
     * @param userUuid 目标账号对外标识
     * @return 无数据的成功响应
     */
    @Audited(action = "ACCOUNT_DELETION_ADMIN_CANCEL", targetType = "USER",
            targetId = "#userUuid", snapshot = false)
    @DeleteMapping("/{userUuid}/deletion")
    public ApiResponse<Void> cancel(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable("userUuid") String userUuid) {
        Long targetUserId = userService.resolvePublicUserId(userUuid);
        accountDeletionService.cancelByAdmin(operatorId(jwt), targetUserId);
        return ApiResponse.success(null);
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
