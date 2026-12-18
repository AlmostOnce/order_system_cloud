package com.hbue.ordering.user.service.impl;

import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.redis.RedisOperationsService;
import com.hbue.ordering.common.web.audit.ManagementAuditLogger;
import com.hbue.ordering.user.api.vo.AccountActivationGrantVO;
import com.hbue.ordering.user.mapper.UserMapper;
import com.hbue.ordering.user.model.UserDO;
import com.hbue.ordering.user.service.AccountActivationService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * 管理端开通链接的权威实现。
 *
 * <p>与找回密码共用同一套凭据设计，但用途隔离：验证码与凭据的 HMAC 前缀、
 * Redis 键前缀都独立，找回密码的验证码不能用于激活，反之亦然。</p>
 *
 * <p>四个关键约束：</p>
 * <ul>
 * <li><b>只对未激活账号签发</b>：查询与更新都带 {@code email_verified_at IS NULL}，
 *     已激活账号不会再进入此流程，避免把正常账号的密码重置掉；</li>
 * <li><b>凭据一次性</b>：确认时用 Lua 脚本按值消费，并发提交只有一方能完成激活；</li>
 * <li><b>版本条件更新</b>：激活更新同时校验邮箱与凭据版本，邮箱或版本在激活过程中
 *     被改动时拒绝旧授权，防止旧凭据重放；</li>
 * <li><b>重新生成即作废旧链接</b>：每个账号只保留最近一次签发的链接指针，新链接
 *     生成后删除上一枚凭据，避免旧链接长期可用。</li>
 * </ul>
 *
 * <p>链接有效期 72 小时。按产品要求链接不发送邮件，只返回给管理端展示并复制转交；
 * 因此不存在「邮件发送失败」分支，生成失败（如链接地址未配置）直接抛给调用方。
 * 学生账号不经此流程，只能手机端邮箱自助注册。</p>
 *
 * <p>继承 {@link ServiceImpl} 复用 MyBatis-Plus 的单表基础能力；原有字段、构造器与领域方法
 * 保持不变，调用边界仍以本类的领域方法为准。</p>
 *
 * @author order-system
 * @date 2026-12-04
 */
@Service
public class AccountActivationServiceImpl extends ServiceImpl<UserMapper, UserDO> implements AccountActivationService {

    /**
     * 凭据生成的安全随机源。
     */
    private static final SecureRandom RANDOM = new SecureRandom();

    /**
     * 开通链接有效期：管理员转交可能隔天甚至跨周末才送达，给足 72 小时。
     */
    private static final Duration INVITE_TTL = Duration.ofHours(72);

    /**
     * 历史验证码换取的凭据有效期：只够完成「校验 → 设置密码」两步。
     */
    private static final Duration GRANT_TTL = Duration.ofMinutes(5);

    /**
     * 历史验证码允许的校验失败次数，超过即作废，防止在线穷举 6 位数字。
     */
    private static final String MAX_CODE_ATTEMPTS = "5";

    /**
     * 管理员重发开通链接的审计动作。
     */
    private static final String ACTION_ACTIVATION_RESEND = "ACCOUNT_ACTIVATION_RESEND";

    /**
     * 审计目标类型：用户。
     */
    private static final String TARGET_TYPE_USER = "USER";

    private final UserMapper users;
    private final RedisOperationsService redis;
    private final PasswordEncoder encoder;
    private final ManagementAuditLogger auditLogger;

    /**
     * 摘要签名密钥，缺失时拒绝服务。
     */
    private final String secret;

    /**
     * 管理端激活页地址；未配置时拒绝签发，避免产生无法打开的链接。
     */
    private final String inviteLinkUrl;

    /**
     * 创建开通链接服务。
     *
     * @param users         用户数据访问
     * @param redis         一次性凭据与链接指针存储
     * @param encoder       密码加密器
     * @param auditLogger   管理操作审计记录器
     * @param secret        摘要签名密钥
     * @param inviteLinkUrl 管理端激活页地址（如 https://admin.example.com/activate）
     */
    public AccountActivationServiceImpl(UserMapper users, RedisOperationsService redis,
                                        PasswordEncoder encoder,
                                        ManagementAuditLogger auditLogger,
                                        @Value("${email.verification.secret:}") String secret,
                                        @Value("${email.activation.link-url:}") String inviteLinkUrl) {
        this.users = users;
        this.redis = redis;
        this.encoder = encoder;
        this.auditLogger = auditLogger;
        this.secret = secret;
        this.inviteLinkUrl = inviteLinkUrl;
    }

    @Override
    public String createInviteLink(String email) {
        String normalized = normalizeEmail(email);
        UserDO target = users.selectActivationTargetByEmail(normalized);
        if (target == null) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "账号不存在、已停用或已激活"
            );
        }
        return buildInviteLink(target);
    }

    @Override
    public AccountActivationGrantVO verify(String email, String code) {
        String normalized = normalizeEmail(email);
        if (code == null || !code.matches("[0-9]{6}")) {
            throw bad("请输入六位邮箱验证码");
        }
        // 验证码一次性消费；失败次数达到上限后脚本直接删除，后续只能重新获取。
        Long verified = redis.executeScript(
                EmailVerificationImpl.CONSUME,
                List.of(codeKey(normalized)),
                digest("code", normalized + "\n" + code),
                MAX_CODE_ATTEMPTS
        );
        if (!Long.valueOf(1).equals(verified)) {
            throw bad("邮箱验证码错误、已过期或已使用");
        }
        UserDO target = users.selectActivationTargetByEmail(normalized);
        if (target == null) {
            throw bad("账号不存在、已停用或已激活，请检查邮箱");
        }
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String token = HexFormat.of().formatHex(bytes);
        // 凭据只保存「用户 + 版本 + 邮箱」三元组：确认时重读数据库比对，
        // 不把密码哈希或任何可用凭据放进 Redis。
        String value = target.getUserId() + "\n" + target.getCredentialVersion() + "\n" + normalized;
        redis.setValue(grantKey(token), value, GRANT_TTL);
        return new AccountActivationGrantVO(token, (int) GRANT_TTL.toSeconds());
    }

    @Override
    @Transactional
    public void confirm(String token, String newPassword) {
        requireSecret();
        if (newPassword == null || newPassword.length() < 6 || newPassword.length() > 64
                || newPassword.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw bad("新密码须为6至64个字符，UTF-8编码不超过72字节");
        }
        if (token == null || !token.matches("[a-f0-9]{64}")) {
            throw bad("激活凭据无效，请重新打开开通链接");
        }
        String value = redis.getValue(grantKey(token));
        if (value == null) {
            throw bad("激活链接或验证码已失效，请联系管理员重新发送");
        }
        String[] fields = value.split("\n", -1);
        if (fields.length != 3) {
            throw bad("激活链接或验证码已失效，请联系管理员重新发送");
        }
        Long userId;
        long version;
        try {
            userId = Long.valueOf(fields[0]);
            version = Long.parseLong(fields[1]);
        } catch (NumberFormatException error) {
            throw bad("激活链接或验证码已失效，请联系管理员重新发送");
        }
        // 行锁读取：确认账号仍是启用、未删除状态，并比对签发凭据时的邮箱与版本。
        UserDO current = users.selectPasswordCredentialForUpdate(userId);
        if (current == null || !fields[2].equals(current.getEmail())
                || !Long.valueOf(version).equals(current.getCredentialVersion())) {
            throw bad("账号状态或邮箱已变化，请重新获取激活链接");
        }
        // 凭据一次性消费：并发提交时只有一方能删除凭据并继续写库。
        Long consumed = redis.executeScript(
                EmailVerificationImpl.CONSUME_MATCHING_TICKET,
                List.of(grantKey(token)),
                value
        );
        if (!Long.valueOf(1).equals(consumed)) {
            throw bad("激活凭据已被使用，请重新获取");
        }
        int updated = users.activateInvitedAccount(
                userId,
                fields[2],
                version,
                encoder.encode(newPassword)
        );
        if (updated != 1) {
            // 唯一索引/版本条件全部满足才会命中一行；0 行说明已激活或状态刚被改动，
            // 不把它当成成功，避免管理员和用户对账号状态产生相反认知。
            throw bad("账号已激活或状态已变化，请联系管理员重新发送链接");
        }
        // 链接已消费，清掉「当前链接」指针；历史验证码流程没有指针，删除为无操作。
        redis.deleteIfEquals(invitePointerKey(userId), digest("grant", token));
    }

    @Override
    public String resendInviteLink(Long operatorId, Long targetUserId) {
        if (operatorId == null) {
            throw new BusinessException(CommonErrorCode.UNAUTHORIZED, "未登录或登录已过期");
        }
        if (targetUserId == null) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "用户 ID 不能为空");
        }
        UserDO target = users.selectActivationTargetById(targetUserId);
        if (target == null) {
            throw new BusinessException(
                    CommonErrorCode.NOT_FOUND,
                    "账号不存在、已停用或已激活"
            );
        }
        String link = buildInviteLink(target);
        // 重新生成不改变账号数据，但属于管理员动作，审计只记「对谁重发了开通链接」，
        // 不记录邮箱与凭据。
        auditLogger.record(
                operatorId,
                ACTION_ACTIVATION_RESEND,
                TARGET_TYPE_USER,
                targetUserId,
                null,
                "activation link resent",
                true
        );
        return link;
    }

    /**
     * 生成并持久化一次性开通链接。
     *
     * <p>新凭据先写入，成功后再删除上一枚凭据并更新指针：全程没有外部发信，
     * 不存在「发送失败但凭据已落库」的分支，因此失败可以直接抛给调用方。
     * 旧链接只在本次新链接可用之后作废，同一账号始终至多一条有效链接。</p>
     *
     * @param target 待激活账号（启用、未删除、邮箱未验证）
     * @return 带一次性凭据的完整链接
     */
    private String buildInviteLink(UserDO target) {
        requireSecret();
        String base = inviteLinkUrl == null ? "" : inviteLinkUrl.trim();
        if (base.isEmpty()) {
            // 没有落地页就生成链接只会制造死链接，宁可让管理员看到明确错误。
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "激活链接地址尚未配置");
        }

        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String token = HexFormat.of().formatHex(bytes);
        String key = grantKey(token);
        String value = target.getUserId() + "\n" + target.getCredentialVersion() + "\n" + target.getEmail();
        String pointerKey = invitePointerKey(target.getUserId());
        String newDigest = digest("grant", token);
        String previousDigest = redis.getValue(pointerKey);

        redis.setValue(key, value, INVITE_TTL);
        String link = base + (base.contains("?") ? "&" : "?") + "token=" + token;
        // 新链接已落库后才作废旧链接：指针只存摘要，Redis 泄露也拿不到可用凭据。
        if (previousDigest != null && previousDigest.matches("[a-f0-9]{64}")
                && !previousDigest.equals(newDigest)) {
            redis.delete("account-activation:grant:" + previousDigest);
        }
        redis.setValue(pointerKey, newDigest, INVITE_TTL);
        return link;
    }

    /**
     * 校验并规范化邮箱。
     *
     * <p>只做格式与长度约束，不查询账号是否存在——账号存在性由各步骤单独判断，
     * 避免把「格式错误」与「账号不可激活」混成同一提示。</p>
     *
     * @param input 原始邮箱
     * @return 小写、去首尾空白的邮箱
     */
    private String normalizeEmail(String input) {
        requireSecret();
        String value = input == null ? "" : input.trim().toLowerCase(Locale.ROOT);
        if (value.length() > 254 || !value.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")) {
            throw bad("请输入正确的邮箱地址");
        }
        return value;
    }

    /**
     * 签名密钥未配置时拒绝服务，不降级为无签名校验。
     */
    private void requireSecret() {
        if (secret == null || secret.length() < 32) {
            throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "邮箱验证服务尚未配置");
        }
    }

    /**
     * 计算带用途隔离的 HMAC 摘要。
     *
     * @param purpose 用途（target / code / grant）
     * @param value   待摘要值
     * @return 小写十六进制摘要
     */
    private String digest(String purpose, String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(
                    ("account-activation\n" + purpose + "\n" + value)
                            .getBytes(StandardCharsets.UTF_8)
            ));
        } catch (java.security.GeneralSecurityException error) {
            throw new IllegalStateException("激活凭据计算失败", error);
        }
    }

    /**
     * 历史验证码 Redis 键：按邮箱摘要区分，不保存明文邮箱。
     *
     * @param email 已规范化邮箱
     * @return Redis 键
     */
    private String codeKey(String email) {
        return "account-activation:code:" + digest("target", email);
    }

    /**
     * 一次性凭据 Redis 键：按凭据摘要存储，Redis 泄露也拿不到可用凭据。
     *
     * @param token 一次性凭据
     * @return Redis 键
     */
    private String grantKey(String token) {
        return "account-activation:grant:" + digest("grant", token);
    }

    /**
     * 账号「当前开通链接」指针键：值为凭据摘要，用于重发时定位并删除旧链接。
     *
     * @param userId 用户 ID
     * @return Redis 键
     */
    private String invitePointerKey(Long userId) {
        return "account-activation:invite:user:" + userId;
    }

    /**
     * 构造带通用错误码的业务异常。
     *
     * @param message 面向用户的提示
     * @return 业务异常
     */
    private static BusinessException bad(String message) {
        return new BusinessException(CommonErrorCode.BAD_REQUEST, message);
    }
}
