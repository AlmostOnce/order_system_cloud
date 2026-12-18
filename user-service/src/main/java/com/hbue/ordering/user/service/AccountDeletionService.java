package com.hbue.ordering.user.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.hbue.ordering.user.model.UserDO;
import com.hbue.ordering.user.api.vo.AccountDeletionCancelTokenVO;
import com.hbue.ordering.user.dto.request.AccountDeletionAuthorizationRequest;
import com.hbue.ordering.user.dto.request.AccountDeletionCancelRequest;
import com.hbue.ordering.user.dto.request.AccountDeletionSubmitRequest;
import com.hbue.ordering.user.vo.AccountDeletionAuthorizationVO;
import com.hbue.ordering.user.vo.AccountDeletionEligibilityVO;
import com.hbue.ordering.user.vo.AccountDeletionSubmitVO;

import java.time.Instant;

/**
 * 学生账号注销业务边界。
 *
 * <p>注销采用“资格核对 → 邮箱验证 → 提交申请 → 72 小时冷静期 → 到期复核匿名化”的状态机。
 * 提交后账号立即失去正常会话，只能通过登录时签发的一次性撤回令牌在冷静期内撤回。</p>
 *
 * <p>除本人流程外，系统管理员还可以代为发起与撤销注销，用于账号持有人无法自行操作
 * （无法登录、需要人工协助）的场景。管理员流程复用同一套冷静期与到期处理，但不要求
 * 邮箱验证码，并在事务内强制「不能注销自己」「不能注销最后一个启用的系统管理员」。</p>
 *
 * <p>接口继承 {@link IService} 复用 MyBatis-Plus 的基础单表能力；业务规则仍由下列领域方法保证，
 * 调用方不要用通用 CRUD 绕过状态与权限判断。</p>
 *
 * @author order-system
 * @date 2026-11-24
 */
public interface AccountDeletionService extends IService<UserDO> {

    /**
     * 查询当前账号的注销资格与阻断项。
     *
     * @param userId 当前登录用户 ID
     * @return 资格视图；依赖无法确认时返回服务不可用
     */
    AccountDeletionEligibilityVO eligibility(Long userId);

    /**
     * 向当前绑定邮箱发送注销验证码。
     *
     * @param userId 当前登录用户 ID
     */
    void sendVerificationCode(Long userId);

    /**
     * 校验注销验证码并签发一次性授权令牌。
     *
     * @param userId  当前登录用户 ID
     * @param request 验证码
     * @return 一次性授权令牌
     */
    AccountDeletionAuthorizationVO authorize(Long userId, AccountDeletionAuthorizationRequest request);

    /**
     * 提交注销申请。
     *
     * <p>事务内重新核对阻断项、余额和邮箱验证状态，成功后递增凭据版本使刷新令牌失效，
     * 并把当前访问令牌加入黑名单，保证提交设备立即下线。重复提交若申请仍待生效，
     * 返回原生效时间且不重置冷静期。</p>
     *
     * @param userId               当前登录用户 ID
     * @param accessTokenId        当前访问令牌的 jti，用于立即加入黑名单
     * @param accessTokenExpiresAt 当前访问令牌过期时间，用于确定黑名单 TTL
     * @param request              授权令牌与余额放弃确认
     * @return 注销生效时间
     */
    AccountDeletionSubmitVO submit(Long userId,
                                   String accessTokenId,
                                   Instant accessTokenExpiresAt,
                                   AccountDeletionSubmitRequest request);

    /**
     * 使用一次性撤回令牌撤回注销申请。
     *
     * <p>该接口不要求登录令牌，调用方只能凭登录时签发的撤回令牌操作本人账号。</p>
     *
     * @param request 撤回令牌
     */
    void cancel(AccountDeletionCancelRequest request);

    /**
     * 为待注销账号签发一次性撤回令牌。
     *
     * <p>仅供认证服务在登录密码校验通过后调用；没有待生效申请时拒绝签发。
     * 冷静期已过但到期扫描尚未处理时返回空令牌，让客户端展示等待状态而不是拒绝登录。</p>
     *
     * @param userId 用户 ID
     * @return 撤回令牌及有效秒数；不可撤回时令牌子段为空
     */
    AccountDeletionCancelTokenVO issueCancelToken(Long userId);

    /**
     * 处理一个已到期的注销账号。
     *
     * <p>由扫描任务在租约保护下逐用户调用。事务内重新核对订单、退款、工单和余额：
     * 仍有阻断项时撤销注销并邮件通知；否则清零余额、写 WRITE_OFF 流水并匿名化账号。</p>
     *
     * @param userId 用户 ID
     */
    void finalizeDueUser(Long userId);

    /**
     * 发送注销生效前提醒。
     *
     * <p>通过条件更新抢占提醒权，同一申请只发送一次；邮件失败只记录日志，不改变注销状态。</p>
     *
     * @param userId 用户 ID
     */
    void sendEffectiveReminder(Long userId);

    /**
     * 管理员代为发起注销。
     *
     * <p>只适用于启用状态的账号：封禁账号需先解封，确保到期处理仍能按正常路径完成匿名化。
     * 不要求邮箱验证码——管理员操作本身就是授权；也不重置已有申请，重复发起返回原生效时间。
     * 事务内重新核对阻断项、余额上限与系统管理员数量，任一项不满足即拒绝。
     * 成功后账号刷新令牌立即失效（凭据版本递增），并通过邮件告知本人可在冷静期内撤回。</p>
     *
     * @param operatorId   当前登录的管理员用户 ID，用于拒绝注销本人
     * @param targetUserId 目标账号用户 ID
     * @return 注销生效时间；已有待生效申请时返回原生效时间
     */
    AccountDeletionSubmitVO initiateByAdmin(Long operatorId, Long targetUserId);

    /**
     * 管理员撤销待生效的注销申请。
     *
     * <p>仅清空注销字段，不改变账号状态与凭据版本；已生效的注销不可撤销。
     * 没有待生效申请时按幂等成功处理，重复点击不会报错。</p>
     *
     * @param operatorId   当前登录的管理员用户 ID
     * @param targetUserId 目标账号用户 ID
     */
    void cancelByAdmin(Long operatorId, Long targetUserId);
}
