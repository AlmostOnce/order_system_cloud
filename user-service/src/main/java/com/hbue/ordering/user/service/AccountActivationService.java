package com.hbue.ordering.user.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.hbue.ordering.user.model.UserDO;
import com.hbue.ordering.user.api.vo.AccountActivationGrantVO;

/**
 * 管理端邀请账号的开通链接服务。
 *
 * <p>职责边界：管理端创建账号后由本服务签发一次性开通链接，链接返回给管理员
 * 线下转交，**不发送邮件**。被邀请人打开链接，在管理端激活页设置登录密码。
 * 账号的创建本身不在这里，避免把「建号」与「凭据签发」揉成一个事务。</p>
 *
 * <p>链接凭据与历史邮箱验证码共用同一套一次性凭据结构（HMAC 摘要存储、数据库
 * 版本校验、原子消费），有效期 72 小时；重新生成会作废旧链接。学生账号不经此
 * 流程：学生端只能本人用邮箱验证码自助注册。</p>
 *
 * <p>接口继承 {@link IService} 复用 MyBatis-Plus 的基础单表能力；业务规则仍由下列领域方法保证，
 * 调用方不要用通用 CRUD 绕过状态与权限判断。</p>
 *
 * @author order-system
 * @date 2026-12-04
 */
public interface AccountActivationService extends IService<UserDO> {

    /**
     * 为待开通的管理端账号签发开通链接。
     *
     * <p>要求邮箱对应的账号处于启用、未删除且邮箱未验证状态。链接只返回给
     * 调用方（管理端）展示，不写入日志、不发送邮件。</p>
     *
     * @param email 被邀请邮箱（内部会规范化）
     * @return 带一次性凭据的完整链接
     * @throws com.hbue.ordering.common.core.exception.BusinessException 账号不可激活或
     *         链接地址未配置时抛出
     */
    String createInviteLink(String email);

    /**
     * 校验邮箱验证码并签发一次性激活凭据。
     *
     * <p>仅用于兼容历史验证码邮件：新开通与重发都不再生成验证码。保留该入口
     * 是为了让已发出的旧邮件在有效期内仍可完成激活，不新增任何发码路径。</p>
     *
     * @param email 被邀请邮箱
     * @param code  6 位邮箱验证码
     * @return 一次性凭据与有效期
     * @throws com.hbue.ordering.common.core.exception.BusinessException 验证码错误、过期、
     *         已使用或账号不存在/已激活时抛出
     */
    AccountActivationGrantVO verify(String email, String code);

    /**
     * 使用一次性凭据设置登录密码并完成激活。
     *
     * <p>凭据可能来自开通链接或历史验证码换取的授权。成功后写入密码哈希、
     * 标记邮箱已验证并递增凭据版本。凭据一次性消费；邮箱或凭据版本在激活过程中
     * 变化时拒绝旧凭据，避免旧授权被重放。</p>
     *
     * @param token       一次性激活凭据
     * @param newPassword 被邀请人设置的登录密码
     * @throws com.hbue.ordering.common.core.exception.BusinessException 凭据失效、密码不合法
     *         或账号状态已变化时抛出
     */
    void confirm(String token, String newPassword);

    /**
     * 管理员重新生成开通链接。
     *
     * <p>新链接签发成功后，此前未使用的链接立即作废；返回的链接由管理端
     * 展示并复制转交，同样不发送邮件。</p>
     *
     * @param operatorId   操作者（系统管理员）用户 ID
     * @param targetUserId 目标账号用户 ID
     * @return 带一次性凭据的完整链接
     * @throws com.hbue.ordering.common.core.exception.BusinessException 目标不存在、已激活
     *         或链接地址未配置时抛出
     */
    String resendInviteLink(Long operatorId, Long targetUserId);
}
