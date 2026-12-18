package com.hbue.ordering.user.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.core.role.RoleCode;
import com.hbue.ordering.common.web.audit.ManagementAuditLogger;
import com.hbue.ordering.common.web.media.FileReferences;
import com.hbue.ordering.user.api.dto.UserPasswordVerifyCommand;
import com.hbue.ordering.user.api.dto.UserRegisterCommand;
import com.hbue.ordering.user.api.error.UserErrorCode;
import com.hbue.ordering.user.api.vo.UserBasicVO;
import com.hbue.ordering.user.dto.request.ChangeOwnEmailRequest;
import com.hbue.ordering.user.dto.request.UpdateProfileRequest;
import com.hbue.ordering.user.client.ViolationWarningClient;
import com.hbue.ordering.user.mapper.UserMapper;
import com.hbue.ordering.user.mapper.UserViolationMapper;
import com.hbue.ordering.user.model.UserDO;
import com.hbue.ordering.user.model.UserViolationDO;
import com.hbue.ordering.user.service.EmailVerification;
import com.hbue.ordering.user.service.NicknameBlacklistService;
import com.hbue.ordering.user.service.UserDataScopeService;
import com.hbue.ordering.user.service.UserService;
import com.hbue.ordering.user.vo.UserProfileVO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.LocalDateTime;

/**
 * 用户业务服务实现。
 *
 * <p>负责 user-service 内部的用户账户读写、密码校验、角色及账号状态维护和
 * 初始管理账号引导。登录密码使用 BCrypt 哈希保存；角色权限只描述可执行的
 * 操作类别，具体数据范围由 {@link UserDataScopeService} 单独维护。管理变更
 * 通过审计记录器留痕，且不跨服务直接访问其他服务的数据库。</p>
 *
 * @author order-system
 * @date 2026-09-20
 */
@Service
public class UserServiceImpl
        extends ServiceImpl<UserMapper, UserDO>
        implements UserService {

    private final com.hbue.ordering.user.service.EmailOwnershipService emailOwnership;

    private static final SecureRandom USER_NUMBER_RANDOM = new SecureRandom();

    /**
     * 用户正常状态。
     */
    private static final Integer USER_STATUS_ENABLED = 1;

    /**
     * 用户停用状态。
     */
    private static final Integer USER_STATUS_DISABLED = 0;

    /**
     * 默认用户角色。
     */
    private static final String DEFAULT_ROLE_CODE = "CUSTOMER";

    /**
     * 系统管理员角色。
     */
    private static final String SYSTEM_ADMIN_ROLE_CODE = "SYSTEM_ADMIN";

    /**
     * 总经理角色。
     */
    private static final String GENERAL_MANAGER_ROLE_CODE = "GENERAL_MANAGER";

    /**
     * 默认账户余额。
     */
    private static final BigDecimal DEFAULT_BALANCE = BigDecimal.ZERO;

    /**
     * 角色分配的审计动作。
     */
    private static final String ACTION_ROLE_ASSIGN = "USER_ROLE_ASSIGN";

    /**
     * 角色分配的审计目标类型。
     */
    private static final String TARGET_TYPE_USER = "USER";

    /**
     * 账号状态变更的审计动作。
     */
    private static final String ACTION_STATUS_UPDATE = "USER_STATUS_UPDATE";

    /**
     * 强制下线的审计动作。
     */
    private static final String ACTION_SESSION_REVOKE = "USER_SESSION_REVOKE";

    /**
     * 头像重置的审计动作。
     */
    private static final String ACTION_AVATAR_RESET = "USER_AVATAR_RESET";

    /**
     * 昵称重置的审计动作（违规昵称处置方案 §5.2 第 8 步）。
     */
    private static final String ACTION_NICKNAME_RESET = "USER_NICKNAME_RESET";

    /**
     * 管理端开通邀请账号的审计动作（2026-12-04）。
     */
    private static final String ACTION_ACCOUNT_CREATE = "ACCOUNT_CREATE";

    /**
     * 违规类型：违规头像（升级制当前唯一计数类型，方案 §3.1）。
     */
    private static final String VIOLATION_TYPE_AVATAR = "AVATAR";

    /**
     * 违规类型：违规昵称（违规昵称处置方案 §4.4）。
     *
     * <p>与 AVATAR 分开计数：混在一个账本会导出「因头像违规被封的人改个昵称
     * 直接升格封 7 天」的错误量刑，两类违规的轻重与整改成本不同。</p>
     */
    private static final String VIOLATION_TYPE_NICKNAME = "NICKNAME";

    /**
     * 昵称处置生成名的最大长度（昵称列宽 VARCHAR(128)，迁移 V18）。
     *
     * <p>处置名固定为「违规昵称#16位hex」共 21 字，远小于列宽。该上限只作
     * 防御性校验，避免将来调大固定前缀时静默突破列宽。</p>
     */
    private static final int NICKNAME_MAX_CODEPOINTS = 128;

    /**
     * 升级制处罚：首违警告（只通知，不封号）。
     */
    private static final String VIOLATION_ACTION_WARN = "WARN";

    /**
     * 升级制处罚：30 天内再犯自动封 7 天。
     */
    private static final String VIOLATION_ACTION_AUTO_BAN = "AUTO_BAN_7D";

    /**
     * 升级制自动封禁的天数（方案 §3.2：二违自动封 7 天，管理员可事后人工干预）。
     */
    private static final int AUTO_BAN_DAYS = 7;

    private static final Logger log = LoggerFactory.getLogger(UserServiceImpl.class);

    private final PasswordEncoder passwordEncoder;
    private final EmailVerification emailVerificationService;

    /**
     * 文件客户端，用于头像重置时按内容封禁并删除原文件。
     */
    private final com.hbue.ordering.common.web.media.ManagedFileClient managedFileClient;

    /**
     * 违规前科数据访问，升级制的计数与记账来源。
     */
    private final UserViolationMapper violationMapper;

    /**
     * 通知服务违规警告客户端，首违警告的告知通道（尽力而为，失败不阻断处罚）。
     */
    private final ViolationWarningClient violationWarningClient;

    /**
     * 服务间共享密钥，通知内部接口鉴权用。
     */
    private final String internalScopeToken;

    /**
     * 昵称黑名单服务：本人改昵称/注册的匹配判定与处置后的自动收录。
     */
    private final NicknameBlacklistService nicknameBlacklistService;

    /**
     * 用户数据范围业务服务，用于为初始总经理写入全平台范围。
     */
    private final UserDataScopeService userDataScopeService;

    /**
     * 管理操作审计记录器。
     */
    private final ManagementAuditLogger auditLogger;

    /**
     * 创建用户业务服务。
     *
     * @param passwordEncoder        密码加密器
     * @param userDataScopeService   用户数据范围业务服务
     * @param auditLogger            管理操作审计记录器
     * @param emailVerificationService 邮箱验证服务
     * @param emailOwnership         邮箱归属服务
     * @param managedFileClient      文件客户端（内容封禁与删除）
     * @param violationMapper        违规前科数据访问
     * @param violationWarningClient 违规警告通知客户端
     * @param internalScopeToken     服务间共享密钥
     */
    public UserServiceImpl(
            PasswordEncoder passwordEncoder,
            UserDataScopeService userDataScopeService,
            ManagementAuditLogger auditLogger,
            EmailVerification emailVerificationService,
            com.hbue.ordering.user.service.EmailOwnershipService emailOwnership,
            com.hbue.ordering.common.web.media.ManagedFileClient managedFileClient,
            UserViolationMapper violationMapper,
            ViolationWarningClient violationWarningClient,
            @Value("${internal.scope.token:}") String internalScopeToken,
            NicknameBlacklistService nicknameBlacklistService
    ) {
        this.emailOwnership = emailOwnership;
        this.passwordEncoder = passwordEncoder;
        this.userDataScopeService = userDataScopeService;
        this.auditLogger = auditLogger;
        this.emailVerificationService = emailVerificationService;
        this.managedFileClient = managedFileClient;
        this.violationMapper = violationMapper;
        this.violationWarningClient = violationWarningClient;
        this.internalScopeToken = internalScopeToken;
        this.nicknameBlacklistService = nicknameBlacklistService;
    }

    @Override
    public Long resolvePublicUserId(String userUuid) {
        if (userUuid == null || !com.hbue.ordering.common.web.security.JwtUserIdentity.PUBLIC_UUID.matcher(userUuid).matches()) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "用户标识格式不正确");
        }
        Long id = baseMapper.selectExistingIdByUuid(userUuid);
        if (id == null) throw new BusinessException(CommonErrorCode.NOT_FOUND, "用户不存在或已停用");
        return id;
    }

    @Override
    public java.util.Map<Long, String> getAvatarUrls(java.util.List<Long> userIds) {
        if (userIds == null || userIds.isEmpty() || userIds.size() > 50
                || userIds.stream().anyMatch(id -> id == null || id <= 0))
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "头像批量查询参数不正确");
        var result = new java.util.LinkedHashMap<Long, String>();
        for (UserDO user : baseMapper.selectAvatars(userIds.stream().distinct().toList())) {
            String url = FileReferences.url(user.getAvatarFileKey());
            result.put(user.getUserId(), url == null ? "" : url);
        }
        return result;
    }

    @Override
    @Transactional
    public void updateOwnAvatar(Long userId, String fileKey) {
        int updated = baseMapper.update(null, new UpdateWrapper<UserDO>()
                .eq("user_id", userId).eq("status", USER_STATUS_ENABLED).isNull("deleted_at")
                .set("avatar_file_key", FileReferences.normalize(fileKey)).set("updated_at", LocalDateTime.now()));
        if (updated != 1) throw new BusinessException(CommonErrorCode.NOT_FOUND, "用户不存在或不可用");
    }

    @Override
    @Transactional
    public UserProfileVO updateOwnProfile(Long userId, UpdateProfileRequest request) {
        // 昵称统一走清洗入口（方案 §3.4）：删除空白与不可见字符。
        // "输入时去掉"比"校验时拒绝"体验好，也让黑名单少掉「加空格绕过」一类变体；
        // 清洗后的值才是查重与落库的值，因此「小 明」和「小明」被判为同一昵称。
        String name = com.hbue.ordering.common.core.nickname.NicknameRules.clean(
                request == null ? null : request.username());
        // 长度按码点校验（清洗在长度校验之前：纯空格输入清洗后为空，同样在这里拒绝）。
        // 不用 String.length()——它数 UTF-16 单元，emoji 算 2，32 个 emoji 会被误拒，
        // 而 MySQL VARCHAR 按码点存储，两侧口径必须一致（方案 §3.4 顺带修的既存 bug）。
        int codePoints = name.codePointCount(0, name.length());
        if (codePoints < com.hbue.ordering.common.core.nickname.NicknameRules.USER_MIN_CODEPOINTS
                || codePoints > com.hbue.ordering.common.core.nickname.NicknameRules.USER_MAX_CODEPOINTS) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "昵称格式不正确");
        }
        // 拒绝形如处置标记的昵称（'#' + 16 位 hex 结尾）：放行会让用户伪造官方处置
        // 标记、冒充已被处置的账号。64 字以内也能拼出这个形态，必须显式拦（方案 §3.2）。
        if (com.hbue.ordering.common.core.nickname.NicknameRules.looksLikeTaggedName(name)) {
            throw new BusinessException(UserErrorCode.NICKNAME_TAG_RESERVED);
        }
        // 黑名单拦截（规范化 + 包含匹配）：违规昵称被处置后原名已进词库，
        // 用户改回原名、改成加标点变体都在这里被拦下；处置名形态由上面的
        // looksLikeTaggedName 校验单独拦截（方案 §3.3）。
        if (nicknameBlacklistService.matchesBlocked(name)) {
            throw new BusinessException(UserErrorCode.NICKNAME_BLOCKED);
        }
        UserDO current = baseMapper.selectProfileForUpdate(userId);
        if (current == null || !Integer.valueOf(1).equals(current.getStatus()) || current.getDeletedAt() != null) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND, "用户不存在或不可用");
        }
        UserDO nameOwner = baseMapper.selectByUsername(name);
        if (nameOwner != null && !userId.equals(nameOwner.getUserId())) {
            throw new BusinessException(CommonErrorCode.CONFLICT, "昵称已被使用");
        }
        try {
            if (baseMapper.updateOwnProfile(userId, name) != 1) {
                throw new BusinessException(CommonErrorCode.NOT_FOUND, "用户不存在或不可用");
            }
        } catch (DuplicateKeyException exception) {
            throw new BusinessException(CommonErrorCode.CONFLICT, "昵称已被使用");
        }
        UserDO saved = baseMapper.selectOwnProfile(userId);
        return new UserProfileVO(saved.getUserUuid(), saved.getUserNo(),
                saved.getUsername(), saved.getRoleCode(), saved.getEmail(), FileReferences.url(saved.getAvatarFileKey()), saved.getCreatedAt());
    }

    @Override
    @Transactional
    public void changeOwnEmail(Long userId, ChangeOwnEmailRequest request) {
        String email = request == null || request.email() == null
                ? "" : request.email().trim().toLowerCase(java.util.Locale.ROOT);
        String authorizationToken = request == null ? null : request.authorizationToken();
        String emailCode = request == null ? null : request.emailCode();
        if (email.length() > 254 || !email.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "请输入正确的新邮箱地址");
        }
        UserDO current = baseMapper.selectProfileForUpdate(userId);
        if (current == null || !Integer.valueOf(1).equals(current.getStatus()) || current.getDeletedAt() != null) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND, "用户不存在或不可用");
        }
        String oldEmail = current.getEmail() == null ? "" : current.getEmail();
        if (oldEmail.equalsIgnoreCase(email)) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "新邮箱与当前邮箱相同");
        }
        emailVerificationService.verifyAuthorization(userId, authorizationToken);
        UserDO emailOwner = baseMapper.selectByEmail(email);
        if (emailOwner != null && !userId.equals(emailOwner.getUserId())) {
            throw new BusinessException(CommonErrorCode.CONFLICT, "邮箱已被使用");
        }
        emailVerificationService.consume(userId, authorizationToken, email, emailCode);
        try {
            if (baseMapper.updateOwnEmail(userId, email) != 1) {
                throw new BusinessException(CommonErrorCode.NOT_FOUND, "用户不存在或不可用");
            }
            emailVerificationService.consumeAuthorization(userId, authorizationToken);
        } catch (DuplicateKeyException exception) {
            throw new BusinessException(CommonErrorCode.CONFLICT, "邮箱已被使用");
        }
    }

    /**
     * 根据用户 ID 查询用户基础信息。
     *
     * @param userId 用户 ID
     * @return 用户基础信息
     * @throws BusinessException 用户不存在、已停用或已删除时抛出
     */
    @Override
    public UserBasicVO getUserById(Long userId) {
        // 查询正常且未删除的用户。
        UserDO userDO = baseMapper.selectAvailableById(
                userId,
                USER_STATUS_ENABLED
        );

        // 用户不存在、已禁用或已删除时统一抛出业务异常。
        if (userDO == null) {
            throw new BusinessException(
                    CommonErrorCode.NOT_FOUND,
                    "用户不存在"
            );
        }

        // 只返回允许对外暴露的用户字段。
        return buildUserBasicVO(userDO);
    }

    /**
     * 注册用户。
     *
     * @param command 用户注册命令
     * @return 注册成功的用户基础信息
     * @throws BusinessException 昵称或邮箱重复时抛出；并发重复由数据库唯一约束兜底
     */
    @Override
    @Transactional
    public UserBasicVO register(UserRegisterCommand command) {
        // 密码校验与昵称校验拆开：注册页「昵称」「密码」是两个输入框，合并提示
        // 会让用户不知道改哪里。昵称先清洗再校验（方案 §3.4），口径与本人改昵称一致。
        if (command == null || command.getPassword() == null || command.getPassword().isBlank()
                || command.getPassword().length() < 6 || command.getPassword().length() > 64
                || command.getPassword().getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "密码格式不正确");
        }
        // 昵称统一走清洗入口：删除空白与不可见字符，清洗后的值才是查重与落库的值。
        String nickname = com.hbue.ordering.common.core.nickname.NicknameRules.clean(
                command == null ? null : command.getUsername());
        // 长度按码点校验（2-64），与 MySQL VARCHAR 的码点口径一致；纯空白输入清洗
        // 后为空，同样在这里被拒。
        int nicknameCodePoints = nickname.codePointCount(0, nickname.length());
        if (nicknameCodePoints < com.hbue.ordering.common.core.nickname.NicknameRules.USER_MIN_CODEPOINTS
                || nicknameCodePoints > com.hbue.ordering.common.core.nickname.NicknameRules.USER_MAX_CODEPOINTS) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "昵称格式不正确");
        }
        // 拒绝形如处置标记的昵称与黑名单词条，理由同 updateOwnProfile（方案 §3.2/§3.3）。
        if (com.hbue.ordering.common.core.nickname.NicknameRules.looksLikeTaggedName(nickname)) {
            throw new BusinessException(UserErrorCode.NICKNAME_TAG_RESERVED);
        }
        if (nicknameBlacklistService.matchesBlocked(nickname)) {
            throw new BusinessException(UserErrorCode.NICKNAME_BLOCKED);
        }
        command.setUsername(nickname);
        if (command.getEmail() == null || command.getEmail().isBlank() || command.getEmail().length() > 254) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "邮箱不能为空或超出长度限制");
        }
        // 分别查重：注册页有「昵称」「邮箱」两个输入框，只有区分是哪一栏命中，
        // 前端才能把错误定位到具体字段，学生才知道该改哪里。
        if (baseMapper.selectByUsername(command.getUsername()) != null) {
            throw new BusinessException(UserErrorCode.USERNAME_TAKEN);
        }
        if (baseMapper.selectByEmail(command.getEmail().trim().toLowerCase(java.util.Locale.ROOT)) != null) {
            throw new BusinessException(UserErrorCode.EMAIL_TAKEN);
        }

        emailOwnership.consumeRegistration(command.getEmail(), command.getEmailVerificationToken());
        // 组装用户持久化对象。
        UserDO userDO = new UserDO();
        userDO.setUserUuid(java.util.UUID.randomUUID().toString());
        userDO.setUserNo(generateUserNo());
        userDO.setUsername(command.getUsername());
        userDO.setEmail(command.getEmail().trim().toLowerCase(java.util.Locale.ROOT));
        userDO.setEmailVerifiedAt(LocalDateTime.now(java.time.ZoneId.of("Asia/Shanghai")));
        userDO.setRoleCode(DEFAULT_ROLE_CODE);
        userDO.setBalance(DEFAULT_BALANCE);

        // 密码必须经过 BCrypt 加密后才能保存。
        userDO.setPasswordHash(
                passwordEncoder.encode(command.getPassword())
        );

        // 设置用户初始状态和版本号。
        userDO.setStatus(USER_STATUS_ENABLED);
        userDO.setVersion(0);

        // 设置创建时间和更新时间。
        LocalDateTime now = LocalDateTime.now();
        userDO.setCreatedAt(now);
        userDO.setUpdatedAt(now);

        try {
            // 保存用户数据。
            saveWithUserNo(userDO);
        } catch (DuplicateKeyException exception) {
            // 并发注册绕过前置查重时，唯一键是唯一可靠的判据；重查一次把冲突字段定位到具体输入框，
            // 查不到（记录已被并发删除）才退回通用冲突，不让学生看到「系统内部异常」。
            throw registrationConflict(userDO.getUsername(), userDO.getEmail());
        }

        // 返回注册成功后的用户基础信息。
        return buildUserBasicVO(userDO);
    }

    /**
     * 把唯一键冲突还原成「昵称被占用」或「邮箱被占用」。
     *
     * <p>并发注册时前置查重会同时通过，只有数据库唯一键能阻止重复写入；
     * 但 {@link DuplicateKeyException} 只说是某个唯一键冲突，不说是哪一个。
     * 这里重查一次两个字段，把冲突定位到具体输入框——注册页据此高亮昵称或邮箱，
     * 而不是笼统提示「已存在」让学生两个都改。</p>
     *
     * <p>重查不到说明冲突记录已被并发删除，此时退回通用冲突码：
     * 学生重试即可成功，不需要更细的原因。</p>
     *
     * @param username 本次注册使用的昵称
     * @param email    本次注册使用的小写邮箱
     * @return 与冲突字段对应的业务异常
     */
    private BusinessException registrationConflict(String username, String email) {
        if (baseMapper.selectByUsername(username) != null) {
            return new BusinessException(UserErrorCode.USERNAME_TAKEN);
        }
        if (baseMapper.selectByEmail(email) != null) {
            return new BusinessException(UserErrorCode.EMAIL_TAKEN);
        }
        return new BusinessException(CommonErrorCode.CONFLICT, "昵称或邮箱已被占用，请更换后重试");
    }


    /**
     * 校验用户账号密码。
     *
     * @param command 用户密码校验命令
     * @return 校验成功的用户基础信息
     * @throws BusinessException 用户不存在、不可用或密码不匹配时统一抛出认证失败
     */
    @Override
    public UserBasicVO authenticate(
            UserPasswordVerifyCommand command
    ) {
        if (command.getAccount() == null || command.getAccount().isBlank() || command.getPassword() == null) {
            throw new BusinessException(CommonErrorCode.UNAUTHORIZED, "账号或密码错误");
        }
        // 仅按永久用户号或规范化后的邮箱登录，昵称不再充当登录账号。
        String account = command.getAccount().trim().toLowerCase(java.util.Locale.ROOT);
        UserDO userDO = baseMapper.selectByAccountForLogin(account);

        // 用户不存在、已封禁或已删除时统一返回认证失败。
        if (userDO == null
                || !Integer.valueOf(1).equals(userDO.getStatus())
                || userDO.getDeletedAt() != null) {
            // 惰性解封（违规处置方案 §2.3）：封禁中的账号登录时检查截止时间，
            // 已到期由条件更新自动恢复（以数据库服务器时间判断，可安全重试），
            // 释放成功后重读账号走正常登录；未到期或永久封禁维持拒绝。
            if (userDO != null && userDO.getDeletedAt() == null
                    && baseMapper.releaseExpiredBan(userDO.getUserId()) > 0) {
                userDO = baseMapper.selectByAccountForLogin(account);
            }
            if (userDO == null
                    || !Integer.valueOf(1).equals(userDO.getStatus())
                    || userDO.getDeletedAt() != null) {
                throw new BusinessException(
                        CommonErrorCode.UNAUTHORIZED,
                        "账号或密码错误"
                );
            }
        }

        // 使用 BCrypt 校验明文密码和数据库密码哈希。
        boolean passwordMatched = passwordEncoder.matches(
                command.getPassword(),
                userDO.getPasswordHash()
        );

        // 密码不匹配时返回统一认证失败信息。
        if (!passwordMatched) {
            throw new BusinessException(
                    CommonErrorCode.UNAUTHORIZED,
                    "账号或密码错误"
            );
        }

        // 认证成功后只返回安全的用户基础信息。
        return buildUserBasicVO(userDO);
    }


    /**
     * 安全引导系统管理员账号。
     *
     * @param username    管理员用户名
     * @param email       管理员邮箱
     * @param rawPassword 管理员明文密码
     * @return 是否实际创建了新账号
     * @throws BusinessException 检查到用户名或邮箱被其他账号占用时抛出
     */
    @Override
    public boolean bootstrapSystemAdmin(
            String username,
            String email,
            String rawPassword
    ) {
        return createBootstrapAccount(
                username,
                email,
                rawPassword,
                SYSTEM_ADMIN_ROLE_CODE
        ) != null;
    }

    /**
     * 安全引导初始总经理账号，并写入其全平台数据范围。
     *
     * <p>账号与范围在同一本地事务内提交：写 user_data_scopes 失败时整体回滚，
     * 不会留下"有总经理但没有范围"的半个状态。</p>
     *
     * @param username    总经理用户名
     * @param email       总经理邮箱
     * @param rawPassword 总经理明文密码
     * @return 是否实际创建了新账号
     * @throws BusinessException 账号冲突或创建全平台范围失败时抛出，事务会回滚账号创建
     */
    @Override
    @Transactional
    public boolean bootstrapGeneralManager(
            String username,
            String email,
            String rawPassword
    ) {
        UserDO createdUser = createBootstrapAccount(
                username,
                email,
                rawPassword,
                GENERAL_MANAGER_ROLE_CODE
        );
        if (createdUser == null) {
            return false;
        }

        // 初始总经理是数据范围授予链的根，必须同时具备全平台范围。
        userDataScopeService.grantPlatformScope(createdUser.getUserId());
        return true;
    }

    /**
     * 修改指定用户的角色编码。
     *
     * @param operatorId   操作者用户 ID
     * @param targetUserId 目标用户 ID
     * @param roleCode     目标角色编码
     * @return 变更后的用户基础信息
     * @throws BusinessException 操作者无效、目标用户不存在、角色非法或试图修改本人角色时抛出
     */
    @Override
    public UserBasicVO assignRole(
            Long operatorId,
            Long targetUserId,
            String roleCode
    ) {
        if (operatorId == null) {
            throw new BusinessException(
                    CommonErrorCode.UNAUTHORIZED,
                    "未登录或登录已过期"
            );
        }
        if (targetUserId == null) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "用户 ID 不能为空"
            );
        }

        // 硬约束①：禁止修改本人角色编码，避免技术角色自我提权。
        if (operatorId.equals(targetUserId)) {
            throw new BusinessException(
                    CommonErrorCode.FORBIDDEN,
                    "禁止修改本人角色编码"
            );
        }

        // 角色白名单校验：只接受 RoleCode 中已定义的编码。
        RoleCode targetRole = RoleCode.findByCode(roleCode);
        if (targetRole == null) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "角色编码不合法：" + roleCode
            );
        }

        // 只操作启用且未删除的账号。
        UserDO targetUser = baseMapper.selectAvailableById(
                targetUserId,
                USER_STATUS_ENABLED
        );
        if (targetUser == null) {
            throw new BusinessException(
                    CommonErrorCode.NOT_FOUND,
                    "用户不存在"
            );
        }

        String beforeRoleCode = targetUser.getRoleCode();
        if (!targetRole.getCode().equals(beforeRoleCode)) {
            // 只写 role_code，不触碰任何业务数据范围。
            // 同时递增 credential_version：JWT 里的角色是签发时快照，且各资源服务只比对 credential_version。
            // 不递增的话，降权用户手里未过期的 Access Token 仍带原管理角色，最长可持续约 30 分钟越权。
            UpdateWrapper<UserDO> update = new UpdateWrapper<>();
            update.eq("user_id", targetUserId)
                    .set("role_code", targetRole.getCode())
                    .setSql("credential_version = credential_version + 1")
                    // 改角色也是一次凭据版本变更：清掉可能残留的「被踢」标记，
                    // 保证标记始终表示最近一次版本变更的原因。
                    .set("sessions_revoked_at", null)
                    .set("updated_at", LocalDateTime.now());
            update(null, update);
            targetUser.setRoleCode(targetRole.getCode());
        }

        auditLogger.record(
                operatorId,
                ACTION_ROLE_ASSIGN,
                TARGET_TYPE_USER,
                targetUserId,
                beforeRoleCode,
                targetRole.getCode(),
                true
        );

        return buildUserBasicVO(targetUser);
    }

    /**
     * 封禁或解封指定账号（违规处置方案 §2）。
     *
     * @param operatorId   操作者用户 ID
     * @param targetUserId 目标用户 ID
     * @param status       目标状态：1 启用（解封），0 封禁
     * @param bannedUntil  封禁截止时间：仅封禁时有意义，缺省表示永久封禁；解封时必须为 null
     * @throws BusinessException 状态值非法、解封携带截止时间、截止时间在过去、用户不存在或封禁最后一个启用的系统管理员时抛出
     */
    @Override
    public void updateUserStatus(
            Long operatorId,
            Long targetUserId,
            Integer status,
            LocalDateTime bannedUntil
    ) {
        if (operatorId == null) {
            throw new BusinessException(
                    CommonErrorCode.UNAUTHORIZED,
                    "未登录或登录已过期"
            );
        }
        if (targetUserId == null) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "用户 ID 不能为空"
            );
        }
        if (!USER_STATUS_ENABLED.equals(status)
                && !USER_STATUS_DISABLED.equals(status)) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "账号状态只能是 0（封禁）或 1（启用）"
            );
        }
        // 量刑校验（方案 §2.2）：解封不接受截止时间——解封语义就是立即恢复，带上时间
        // 只能说明调用方语义混乱；封禁时给出的截止时间必须晚于服务器当前时间（不信任
        // 客户端时间， LocalDateTime 由请求体反序列化而来，但"现在"以服务器为准）。
        if (USER_STATUS_ENABLED.equals(status) && bannedUntil != null) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "解封不接受封禁截止时间"
            );
        }
        if (USER_STATUS_DISABLED.equals(status)
                && bannedUntil != null && !bannedUntil.isAfter(LocalDateTime.now())) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "封禁截止时间必须晚于当前时间"
            );
        }

        // 账号状态变更需要读到已封禁账号，因此按"未删除"而不按"启用"查询。
        UserDO targetUser = baseMapper.selectNotDeletedById(targetUserId);
        if (targetUser == null) {
            throw new BusinessException(
                    CommonErrorCode.NOT_FOUND,
                    "用户不存在"
            );
        }

        Integer beforeStatus = targetUser.getStatus();
        if (status.equals(beforeStatus)) {
            // 目标状态与当前一致：幂等返回，不写库也不审计。
            return;
        }

        // 注销冷静期内禁止封禁：到期任务要求账号仍处于启用状态才会匿名化，封禁会让
        // 申请永远停在“待生效”，也不会再发任何通知；需要封禁时先撤销注销。
        if (USER_STATUS_DISABLED.equals(status) && targetUser.getDeletionEffectiveAt() != null) {
            throw new BusinessException(
                    CommonErrorCode.CONFLICT,
                    "账号已进入注销冷静期，请先撤销注销再封禁"
            );
        }

        // 硬约束③：禁止封禁最后一个启用的系统管理员，避免"无人可管理"。
        if (USER_STATUS_DISABLED.equals(status)
                && SYSTEM_ADMIN_ROLE_CODE.equals(targetUser.getRoleCode())) {
            Long enabledAdmins = baseMapper.selectCount(
                    new QueryWrapper<UserDO>()
                            .eq("role_code", SYSTEM_ADMIN_ROLE_CODE)
                            .eq("status", USER_STATUS_ENABLED)
                            .isNull("deleted_at")
            );
            if (enabledAdmins != null && enabledAdmins <= 1) {
                throw new BusinessException(
                        CommonErrorCode.CONFLICT,
                        "禁止封禁最后一个启用的系统管理员"
                );
            }
        }

        // 只有通过最后一个管理员保护后才更新状态与量刑字段。封禁写入截止时间
        //（可为 NULL 即永久）；解封必须清掉历史截止时间——残留的过去时间会被
        // 登录惰性解封的 releaseExpiredBan 条件误判，虽然条件里同时要求 status=0
        // 兜了一层，显式清空让列状态始终与语义一致（status=1 时 banned_until 必为空）。
        UpdateWrapper<UserDO> update = new UpdateWrapper<>();
        update.eq("user_id", targetUserId)
                .set("status", status)
                .set("updated_at", LocalDateTime.now());
        if (USER_STATUS_DISABLED.equals(status)) {
            update.set("banned_until", bannedUntil);
        } else {
            update.set("banned_until", null);
        }
        update(null, update);

        // 审计新值带量刑：形如 "0:2026-12-08T00:00"，永久封禁只写状态值——
        // 审计里能直接看出这次封禁有没有到期时间、到期是何时。
        String afterValue = USER_STATUS_DISABLED.equals(status) && bannedUntil != null
                ? status + ":" + bannedUntil
                : String.valueOf(status);
        auditLogger.record(
                operatorId,
                ACTION_STATUS_UPDATE,
                TARGET_TYPE_USER,
                targetUserId,
                String.valueOf(beforeStatus),
                afterValue,
                true
        );
    }

    /**
     * 强制指定账号的全部会话下线。
     *
     * <p>只递增 {@code credential_version}，账号状态与角色原样保留。资源服务按 JWT 里的
     * 凭据版本比对，认证服务刷新时比对 Refresh Token 里的版本，所以两类令牌一起失效；
     * 目标账号重新登录即恢复正常，不需要额外解封。</p>
     *
     * <p>与"停用"的分工：停用阻止的是下一次**登录**，下线终止的是**已经登录**的会话。
     * 两者不能互相替代——只踢人不禁号，只能用这里。</p>
     *
     * @param operatorId   操作者用户 ID
     * @param targetUserId 目标用户 ID
     * @throws BusinessException 操作者无效或目标用户不存在时抛出
     */
    @Override
    public void revokeUserSessions(
            Long operatorId,
            Long targetUserId
    ) {
        if (operatorId == null) {
            throw new BusinessException(
                    CommonErrorCode.UNAUTHORIZED,
                    "未登录或登录已过期"
            );
        }
        if (targetUserId == null) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "用户 ID 不能为空"
            );
        }

        // 与改角色同一条硬约束：页面已对本人置灰，服务端兜底拦截，防止绕过前端误踢自己。
        // 放在查库之前：必然拒绝的操作不该消耗数据库访问。
        if (operatorId.equals(targetUserId)) {
            throw new BusinessException(
                    CommonErrorCode.FORBIDDEN,
                    "不能对本人执行强制下线，请使用退出登录"
            );
        }

        // 已停用账号也允许下线：停用只是拒绝下一次登录，存量令牌同样需要作废。
        UserDO targetUser = baseMapper.selectNotDeletedById(targetUserId);
        if (targetUser == null) {
            throw new BusinessException(
                    CommonErrorCode.NOT_FOUND,
                    "用户不存在"
            );
        }

        long beforeVersion = targetUser.getCredentialVersion() == null
                ? 0L
                : targetUser.getCredentialVersion();
        UpdateWrapper<UserDO> update = new UpdateWrapper<>();
        update.eq("user_id", targetUserId)
                .setSql("credential_version = credential_version + 1")
                // 写入「被踢」标记：这是唯一写入该列的路径。目标账号下次刷新令牌时，
                // 认证服务读到版本不一致 + 标记在，即可返回「被强制下线」的准确文案；
                // 标记不在则说明是改密码等原因，文案保持不变。
                .set("sessions_revoked_at", LocalDateTime.now())
                .set("updated_at", LocalDateTime.now());
        update(null, update);

        // 前后值是凭据版本号：审计里能看出这次下线确实发生了，而不是一次幂等空操作。
        auditLogger.record(
                operatorId,
                ACTION_SESSION_REVOKE,
                TARGET_TYPE_USER,
                targetUserId,
                String.valueOf(beforeVersion),
                String.valueOf(beforeVersion + 1),
                true
        );
    }

    /**
     * 一键重置指定账号的违规头像，并按处罚升级制自动量刑（违规处置方案 §3）。
     *
     * <p>四步处置：按内容封禁并删除原文件（先做——失败时本地尚未清列，可整体重试；
     * 顺序反过来会留下「列清了、内容没封住」的窗口）→ 清空 {@code avatar_file_key}
     * （评论/评价读实时头像，全端展示立即回落默认头像）→ 审计记录原文件键 →
     * 升级制量刑（查 30 天前科 → 首违警告 / 再犯自动封 7 天 → 记一条前科）。
     * 条件更新带旧文件键：并发处置时只有一方生效，另一方可见地失败。</p>
     *
     * <p>升级制只对「封禁头像」这一类操作计数，管理员手动封禁（启停接口）不进前科；
     * 警告通知是尽力而为：调用失败只记日志，不回滚重置、不回滚前科、不阻断自动封禁；
     * 前科插入与自动封禁与重置同事务，失败整体回滚后重试即可（重置幂等安全）。</p>
     *
     * @param operatorId   操作者（管理员）用户 ID
     * @param targetUserId 目标用户 ID
     * @throws BusinessException 目标不存在、未设置自定义头像、并发处置冲突或文件服务不可用时抛出
     */
    @Override
    @Transactional
    public void resetUserAvatar(
            Long operatorId,
            Long targetUserId
    ) {
        if (operatorId == null) {
            throw new BusinessException(
                    CommonErrorCode.UNAUTHORIZED,
                    "未登录或登录已过期"
            );
        }
        if (targetUserId == null) {
            throw new BusinessException(
                    CommonErrorCode.BAD_REQUEST,
                    "用户 ID 不能为空"
            );
        }

        // 与强制下线同一条防自我操作硬约束：处置动作不该发生在操作者自己身上。
        if (operatorId.equals(targetUserId)) {
            throw new BusinessException(
                    CommonErrorCode.FORBIDDEN,
                    "不能对本人执行头像处置，请走个人资料自助修改"
            );
        }

        // 行锁读取：已封禁账号的头像同样在线上挂着，处置不应被状态挡住，因此不筛 status。
        UserDO targetUser = baseMapper.selectAdministrationForUpdate(targetUserId);
        if (targetUser == null) {
            throw new BusinessException(
                    CommonErrorCode.NOT_FOUND,
                    "用户不存在"
            );
        }

        String oldFileKey = targetUser.getAvatarFileKey();
        if (oldFileKey == null || oldFileKey.isBlank()) {
            // 没有自定义头像就没有处置对象：显式 409 而不是静默成功，重复点击要可见。
            throw new BusinessException(
                    CommonErrorCode.CONFLICT,
                    "目标账号未设置自定义头像"
            );
        }

        // 第一步：按内容封禁并删除原文件。文件服务不可用时此处抛出，
        // 本地列未清，目标头像仍指向已删除文件（显示回落失败图），整体重试即可收敛。
        managedFileClient.banAndDeleteContent(
                oldFileKey,
                "违规头像处置（目标用户 " + targetUserId + "）",
                operatorId
        );

        // 第二步：清空头像列。条件带旧文件键，并发重置时只有一方生效。
        int updated = baseMapper.clearAvatarFileKey(targetUserId, oldFileKey);
        if (updated != 1) {
            throw new BusinessException(
                    CommonErrorCode.CONFLICT,
                    "头像已被并发处置，请刷新后确认"
            );
        }

        // 审计记录原文件键：封禁的是内容、删的是文件，审计里要能追溯到当时清掉的是哪个键。
        auditLogger.record(
                operatorId,
                ACTION_AVATAR_RESET,
                TARGET_TYPE_USER,
                targetUserId,
                oldFileKey,
                "",
                true
        );

        // 第三步：升级制量刑（方案 §3.2）。先查窗口内前科（不含本次），再决定处罚并记账；
        // 两步都在同一事务与行锁保护内，并发处置已被上面的条件更新串行化，计数不会翻倍。
        long recentCount = violationMapper.countRecentViolations(targetUserId, VIOLATION_TYPE_AVATAR);
        String action = recentCount == 0 ? VIOLATION_ACTION_WARN : VIOLATION_ACTION_AUTO_BAN;
        boolean shouldWarn = recentCount == 0;
        if (recentCount > 0) {
            // 30 天内再犯：自动封 7 天。两种情况降级为警告——
            // ① 目标已经是封禁状态：自动封禁不能覆盖更重的既有量刑（如永久封禁）；
            // ② 目标是最后一个启用的系统管理员：自动量刑也不能把系统推向"无人可管理"。
            boolean applied = applyAutoBanAfterRepeatViolation(operatorId, targetUserId, targetUser);
            if (!applied) {
                action = VIOLATION_ACTION_WARN;
                shouldWarn = true;
            }
        }

        // 记一条前科：detail 带被封的原文件键，审计可追溯；action 是实际执行的处罚。
        UserViolationDO violation = new UserViolationDO();
        violation.setUserId(targetUserId);
        violation.setType(VIOLATION_TYPE_AVATAR);
        violation.setDetail(oldFileKey);
        violation.setAction(action);
        violation.setOperatorId(operatorId);
        violationMapper.insert(violation);

        // 警告通知放事务提交后执行（§3.4）：外部 HTTP 调用不拖长行锁持有时间；
        // 失败只记日志——处罚是主业务，通知只是附带的告知义务，不能因通知失败回滚。
        final String warnAction = action;
        final Long violationId = violation.getId();
        Runnable warnTask = () -> sendViolationWarningQuietly(
                targetUserId, operatorId, violationId, VIOLATION_TYPE_AVATAR, oldFileKey, warnAction);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    warnTask.run();
                }
            });
        } else {
            warnTask.run();
        }
    }

    /**
     * 一键重置指定账号的违规昵称，并按处罚升级制自动量刑（违规昵称处置方案 §5.2）。
     *
     * <p>处理顺序与失败语义见接口注释与方案 §8。三个关键点：</p>
     * <ul>
     * <li><b>内部写路径</b>：条件更新 {@code username = :old} 防并发，不走本人改昵称
     *     的校验——处置名是固定的「违规昵称#16位hex」，原昵称已单独进黑名单，
     *     复用本人校验只会自相矛盾；</li>
     * <li><b>令牌作废</b>：昵称随 JWT 下发，不作废旧令牌则最长 30 分钟内仍能以旧昵称
     *     发言，因此递增凭据版本并写「被踢」标记（认证服务的提示文案依赖该标记）；</li>
     * <li><b>重复提交幂等</b>：改名成功但通知失败时管理员会再点一次，靠前科 detail
     *     的 {@code 旧=>新} 识别重复提交，避免 hash 被二次更换、前科多记一条。</li>
     * </ul>
     */
    @Override
    @Transactional
    public com.hbue.ordering.user.vo.NicknameResetVO resetNickname(
            Long operatorId, Long targetUserId) {
        if (operatorId == null) {
            throw new BusinessException(CommonErrorCode.UNAUTHORIZED, "未登录或登录已过期");
        }
        if (targetUserId == null) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "用户 ID 不能为空");
        }
        // 防自我操作硬约束：与头像处置、强制下线同一条，页面置灰之外服务端兜底。
        if (operatorId.equals(targetUserId)) {
            throw new BusinessException(
                    CommonErrorCode.FORBIDDEN,
                    "不能对本人执行昵称处置，请走个人资料自助修改"
            );
        }

        // 行锁读取目标账号（不筛 status：已封禁账号的昵称同样挂在线上）。
        UserDO targetUser = baseMapper.selectAdministrationForUpdate(targetUserId);
        if (targetUser == null) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND, "用户不存在");
        }
        String oldName = targetUser.getUsername();

        // 第 3 步：生成目标昵称。新昵称一律由系统生成，管理员不能指定：
        // 固定前缀「违规昵称」+ '#' + 16 位随机 hex，不保留原昵称——
        // 原名通常是引流或辱骂文本，继续外显等于没有处置。标记口径固定，
        // 不存在「指定名是否违规」的二次判断。
        // 重复提交幂等（第 3.a 步）：最近一条 NICKNAME 前科的 detail 以
        // "=>" + 当前昵称 结尾，说明上次处置已生效且昵称未被用户改走，
        // 直接返回上次结果——不重复记账、不重复计罚、不重复踢人。
        UserViolationDO latest = violationMapper.selectLatestViolation(targetUserId, VIOLATION_TYPE_NICKNAME);
        if (latest != null && latest.getDetail() != null
                && latest.getDetail().endsWith("=>" + oldName)) {
            String previousNewName = latest.getDetail()
                    .substring(0, latest.getDetail().length() - ("=>" + oldName).length());
            return new com.hbue.ordering.user.vo.NicknameResetVO(
                    previousNewName, true, latest.getAction());
        }
        // 系统生成（第 3.b/4 步）：固定前缀 + '#' + 16 位随机 hex。
        // 唯一键冲突时重新生成，最多 5 次；64 bit 随机空间下 5 连撞概率可忽略，
        // 仍冲突直接失败让管理员稍后重试（管理员不能指定替代名）。
        String newName = com.hbue.ordering.common.core.nickname.NicknameRules.buildViolationName();
        for (int attempt = 0; attempt < 5; attempt++) {
            UserDO owner = baseMapper.selectByUsername(newName);
            if (owner == null) {
                break;
            }
            newName = com.hbue.ordering.common.core.nickname.NicknameRules.buildViolationName();
        }
        if (baseMapper.selectByUsername(newName) != null) {
            throw new BusinessException(CommonErrorCode.CONFLICT, "昵称生成冲突，请稍后重试");
        }
        // 防御性上限：固定前缀 4 字 + 1 + 16 位标记，正常不会触发。
        if (newName.codePointCount(0, newName.length()) > NICKNAME_MAX_CODEPOINTS) {
            throw new BusinessException(CommonErrorCode.CONFLICT, "昵称生成冲突，请稍后重试");
        }

        // 第 5 步：条件更新（带旧值防并发）。行锁读之后、本更新之前若发生并发处置
        //（另一管理员先改了名），影响 0 行，显式 409 让管理员刷新后确认。
        int updated = baseMapper.resetNickname(targetUserId, oldName, newName);
        if (updated != 1) {
            throw new BusinessException(CommonErrorCode.CONFLICT, "昵称已被并发处置，请刷新后确认");
        }

        // 第 6 步：作废旧令牌（递增凭据版本 + 写「被踢」标记）。必须与改名同事务——
        // 只改名不作废令牌，旧访问令牌在剩余有效期内仍能以旧昵称发评论（方案 D4）。
        baseMapper.revokeSessionsAfterNicknameReset(targetUserId);

        // 第 7 步：原昵称收进黑名单（同事务）。收录失败整体回滚，避免「名字改了但
        // 原名没进黑名单、用户立刻改回去」的窗口。
        boolean blacklisted = nicknameBlacklistService.collectAfterReset(oldName, operatorId);

        // 第 8 步：审计 before/after 都记昵称原文，处置链路可追溯。
        auditLogger.record(
                operatorId,
                ACTION_NICKNAME_RESET,
                TARGET_TYPE_USER,
                targetUserId,
                oldName,
                newName,
                true
        );

        // 第 9 步：升级制量刑（NICKNAME 独立账本）。窗口内前科不含本次；
        // 已封禁或最后一个启用的系统管理员时 applyAutoBan 返回 false，降级为警告。
        long recentCount = violationMapper.countRecentViolations(targetUserId, VIOLATION_TYPE_NICKNAME);
        String action = recentCount == 0 ? VIOLATION_ACTION_WARN : VIOLATION_ACTION_AUTO_BAN;
        if (recentCount > 0) {
            boolean applied = applyAutoBanAfterRepeatViolation(operatorId, targetUserId, targetUser);
            if (!applied) {
                action = VIOLATION_ACTION_WARN;
            }
        }

        // 前科 detail 存「旧=>新」：重复提交判定（第 3.a 步）据此还原上次结果，
        // 不必解析审计日志；原名（≤64）+ 2 + 固定名（21）字符在 VARCHAR(255) 内。
        UserViolationDO violation = new UserViolationDO();
        violation.setUserId(targetUserId);
        violation.setType(VIOLATION_TYPE_NICKNAME);
        violation.setDetail(oldName + "=>" + newName);
        violation.setAction(action);
        violation.setOperatorId(operatorId);
        violationMapper.insert(violation);

        // 第 10 步：警告通知放事务提交后（昵称文案带新昵称，用户得知道自己现在叫什么）。
        final String warnAction = action;
        final Long violationId = violation.getId();
        final String finalNewName = newName;
        Runnable warnTask = () -> sendViolationWarningQuietly(
                targetUserId, operatorId, violationId, VIOLATION_TYPE_NICKNAME, finalNewName, warnAction);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    warnTask.run();
                }
            });
        } else {
            warnTask.run();
        }

        return new com.hbue.ordering.user.vo.NicknameResetVO(newName, blacklisted, action);
    }

    /**
     * 管理端开通邀请账号（2026-12-04）。
     *
     * <p>补齐「初始账号只有引导脚本、没有管理入口」的缺口，同时保留安全边界：
     * 管理员只决定用户名、邮箱和角色，不设定密码；账号创建为「启用但邮箱未验证」，
     * 被邀请人凭管理员转交的一次性开通链接自行设置密码后才算激活。姓名与邮箱校验沿用
     * 本人注册的口径（清洗、2–64 码点、处置标记与黑名单、邮箱规范化查重），避免
     * 管理端成为绕过昵称治理或制造重复邮箱的旁路。</p>
     *
     * <p>初始密码写入一个无明文的随机哈希：列要求非空，任何人都不知道原文，
     * 激活确认时整体覆盖为本人设置的密码。营销/数据范围不属于开通职责，
     * 账号创建后由业务管理角色单独授予。</p>
     *
     * @param operatorId 操作者（系统管理员）用户 ID
     * @param request    用户名、邮箱与目标角色
     * @return 开通结果；{@code inviteLink} 由控制器生成链接后回填
     */
    @Override
    @Transactional
    public com.hbue.ordering.user.vo.AdminAccountCreateResultVO createInvitedAccount(
            Long operatorId, com.hbue.ordering.user.dto.request.CreateAdminAccountRequest request) {
        if (operatorId == null) {
            throw new BusinessException(CommonErrorCode.UNAUTHORIZED, "未登录或登录已过期");
        }
        if (request == null) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "请求不能为空");
        }
        // 角色只接受运营角色：学生账号必须本人注册，管理端代建会绕开邮箱归属验证，
        // 也违背「学生端只承载 CUSTOMER 自助注册」的产品边界。
        String roleInput = request.roleCode() == null ? null : request.roleCode().trim();
        RoleCode role = RoleCode.findByCode(roleInput);
        if (role == null) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "角色编码不合法");
        }
        if (role == RoleCode.CUSTOMER) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "学生账号由本人注册，管理端不代建");
        }

        // 用户名与本人改昵称同口径：先清洗再校验，清洗后的值才用于查重与落库。
        String username = com.hbue.ordering.common.core.nickname.NicknameRules.clean(request.username());
        int codePoints = username.codePointCount(0, username.length());
        if (codePoints < com.hbue.ordering.common.core.nickname.NicknameRules.USER_MIN_CODEPOINTS
                || codePoints > com.hbue.ordering.common.core.nickname.NicknameRules.USER_MAX_CODEPOINTS) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "昵称格式不正确");
        }
        // 拒绝处置标记形态与黑名单词条：管理端建普通账号也不应留下可冒充官方标记的名字。
        if (com.hbue.ordering.common.core.nickname.NicknameRules.looksLikeTaggedName(username)) {
            throw new BusinessException(UserErrorCode.NICKNAME_TAG_RESERVED);
        }
        if (nicknameBlacklistService.matchesBlocked(username)) {
            throw new BusinessException(UserErrorCode.NICKNAME_BLOCKED);
        }

        // 邮箱统一小写去空格：查重键与后续激活、登录使用同一个值，避免大小写差异绕过唯一约束。
        String email = request.email() == null ? "" : request.email().trim().toLowerCase(java.util.Locale.ROOT);
        if (email.length() > 254 || !email.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "请输入正确的邮箱地址");
        }
        if (baseMapper.selectByUsername(username) != null) {
            throw new BusinessException(UserErrorCode.USERNAME_TAKEN);
        }
        if (baseMapper.selectByEmail(email) != null) {
            throw new BusinessException(UserErrorCode.EMAIL_TAKEN);
        }

        UserDO userDO = new UserDO();
        userDO.setUserUuid(java.util.UUID.randomUUID().toString());
        userDO.setUserNo(generateUserNo());
        userDO.setUsername(username);
        userDO.setEmail(email);
        // 邮箱验证时间留空：激活成功时写入；认证服务据此阻止未激活账号登录，
        // 也保证「账号存在」不等于「邮箱归属已验证」。
        userDO.setEmailVerifiedAt(null);
        userDO.setRoleCode(role.getCode());
        userDO.setBalance(DEFAULT_BALANCE);
        // 无明文随机密码：列非空要求有值，但没有任何人能知道原文；
        // 激活确认会用本人密码整体覆盖。
        userDO.setPasswordHash(passwordEncoder.encode(java.util.UUID.randomUUID().toString()));
        userDO.setStatus(USER_STATUS_ENABLED);
        userDO.setVersion(0);

        LocalDateTime now = LocalDateTime.now();
        userDO.setCreatedAt(now);
        userDO.setUpdatedAt(now);

        try {
            saveWithUserNo(userDO);
        } catch (DuplicateKeyException exception) {
            // 并发开通时唯一索引兜底；重查一次把冲突定位到用户名或邮箱。
            throw registrationConflict(username, email);
        }

        // 审计只记录用户名与角色，不把邮箱写进审计快照，避免扩大个人信息留存面。
        auditLogger.record(
                operatorId,
                ACTION_ACCOUNT_CREATE,
                TARGET_TYPE_USER,
                userDO.getUserId(),
                null,
                "role=" + role.getCode() + ";username=" + username,
                true
        );

        return new com.hbue.ordering.user.vo.AdminAccountCreateResultVO(
                userDO.getUserUuid(),
                userDO.getUserNo(),
                username,
                role.getCode(),
                email,
                null
        );
    }

    /**
     * 30 天内再犯后的自动封禁（方案 §3.2：升级是自动量刑、不是终审）。
     *
     * <p>写 {@code status=0} 与 {@code banned_until = now + 7 天}，封禁即时生效——
     * 存量令牌在下一次请求即 401、登录被拦。以触发处置的管理员身份写一条
     * {@code USER_STATUS_UPDATE} 审计，新值注明升级制自动量刑，与管理员手动封禁可区分。</p>
     *
     * <p>两种情况不执行并返回 false（调用方降级为警告）：
     * ① 目标当前已是封禁状态——再写会把既有量刑（含永久封禁）覆盖成 7 天，绝不允许；
     * ② 目标是最后一个启用的系统管理员——自动量刑同样不得造成"无人可管理"死局。</p>
     *
     * @param operatorId   触发处置的管理员用户 ID（审计记录操作者）
     * @param targetUserId 目标用户 ID
     * @param targetUser   行锁内读到的目标账号
     * @return true 表示自动封禁已执行；false 表示被安全规则降级为警告
     */
    private boolean applyAutoBanAfterRepeatViolation(Long operatorId, Long targetUserId, UserDO targetUser) {
        // 目标已封禁：不覆盖既有量刑。
        if (!USER_STATUS_ENABLED.equals(targetUser.getStatus())) {
            return false;
        }
        // 注销冷静期内不再叠加封禁：封禁会让到期任务因 status≠1 跳过，注销永远停在待生效。
        if (targetUser.getDeletionEffectiveAt() != null) {
            log.warn("升级制自动封禁被注销冷静期拦截：userId={}，降级为警告", targetUserId);
            return false;
        }
        // 最后管理员保护：与手动封禁共用硬约束③。
        if (SYSTEM_ADMIN_ROLE_CODE.equals(targetUser.getRoleCode())) {
            Long enabledAdmins = baseMapper.selectCount(
                    new QueryWrapper<UserDO>()
                            .eq("role_code", SYSTEM_ADMIN_ROLE_CODE)
                            .eq("status", USER_STATUS_ENABLED)
                            .isNull("deleted_at")
            );
            if (enabledAdmins != null && enabledAdmins <= 1) {
                log.warn("升级制自动封禁被最后管理员保护拦截：userId={}，降级为警告", targetUserId);
                return false;
            }
        }

        LocalDateTime bannedUntil = LocalDateTime.now().plusDays(AUTO_BAN_DAYS);
        UpdateWrapper<UserDO> update = new UpdateWrapper<>();
        update.eq("user_id", targetUserId)
                .set("status", USER_STATUS_DISABLED)
                .set("banned_until", bannedUntil)
                .set("updated_at", LocalDateTime.now());
        update(null, update);

        // 审计新值格式与手动封禁一致（"状态:截止时间"），追加自动量刑标记供审计区分。
        auditLogger.record(
                operatorId,
                ACTION_STATUS_UPDATE,
                TARGET_TYPE_USER,
                targetUserId,
                String.valueOf(targetUser.getStatus()),
                USER_STATUS_DISABLED + ":" + bannedUntil + ":AUTO_BAN_7D",
                true
        );
        return true;
    }

    /**
     * 发送违规警告站内信，尽力而为（方案 §3.3：通知失败不阻断）。
     *
     * <p>在事务提交后执行；任何异常（通知服务不可用、网络超时等）只记 WARN 日志，
     * 不向上抛——调用方是 afterCommit 回调，抛出也无济于事且会污染日志。</p>
     *
     * <p>文案按违规类型分支（方案 §6）：头像与昵称共用同一通知通道与处罚账本结构，
     * 但正文必须说清「重置的是什么、接下来该做什么」；昵称文案额外带新昵称并
     * 要求 24 小时内改合规——「标记式」处置不改写原文，整改要靠用户自己改名。</p>
     *
     * @param targetUserId 被警告的违规者
     * @param operatorId   触发处置的管理员
     * @param violationId  前科记录 ID（幂等事件标识）
     * @param type         违规类型（AVATAR / NICKNAME，决定文案口径）
     * @param detail       处置上下文：头像为原文件键；昵称为新昵称（用于站内信展示）
     * @param action       实际执行的处罚（决定通知文案）
     */
    private void sendViolationWarningQuietly(
            Long targetUserId, Long operatorId, Long violationId, String type, String detail, String action) {
        try {
            String content;
            String title;
            if (VIOLATION_TYPE_NICKNAME.equals(type)) {
                // 昵称口径：新昵称必须出现在正文里，否则用户不知道自己现在叫什么。
                if (VIOLATION_ACTION_AUTO_BAN.equals(action)) {
                    title = "账号已被封禁";
                    content = "您的昵称再次违规，已被重置为「" + detail + "」，账号已被自动封禁 7 天。"
                            + "解封后请设置合规昵称。";
                } else {
                    title = "昵称违规警告";
                    content = "您的昵称违反社区规范，已被重置为「" + detail + "」。这是首次违规，仅作警告；"
                            + "请在 24 小时内设置合规昵称，30 天内再次违规将被自动封禁 7 天。";
                }
            } else {
                // 头像口径：维持既有文案不变（正文不含文件键，用户无需知道）。
                if (VIOLATION_ACTION_AUTO_BAN.equals(action)) {
                    title = "账号已被封禁";
                    content = "您的头像再次违规已被重置，账号已被自动封禁 7 天。请遵守社区规范，解封后请更换合规头像。";
                } else {
                    title = "头像违规警告";
                    content = "您的头像违反社区规范已被重置。这是首次违规，仅作警告；30 天内再次违规将被自动封禁 7 天。";
                }
            }
            java.util.Map<String, Object> request = new java.util.HashMap<>();
            request.put("recipientId", targetUserId);
            request.put("eventId", "violation:" + violationId);
            request.put("title", title);
            request.put("content", content);
            violationWarningClient.sendViolationWarning(internalScopeToken, request);
        } catch (Exception e) {
            // 尽力而为：处罚已生效（重置/自动封禁/前科均已提交），通知失败不追溯。
            log.warn("违规警告通知发送失败（不阻断处罚）：userId={}, violationId={}, operatorId={}, type={}, detail={}",
                    targetUserId, violationId, operatorId, type, detail, e);
        }
    }

    /**
     * 按固定角色安全创建引导账号。
     *
     * <p>三种结果：目标账号已是启用且未删除的目标角色时返回 {@code null} 表示跳过；
     * 用户名被其他账号占用、邮箱被任何其他账号占用、或目标角色处于禁用/删除状态时
     * 抛出冲突；其余情况创建账号并返回持久化对象。</p>
     *
     * @param username    引导用户名
     * @param email       引导邮箱
     * @param rawPassword 引导明文密码
     * @param roleCode    固定角色编码
     * @return 新建的用户持久化对象；已存在目标角色时返回 null
     */
    private UserDO createBootstrapAccount(
            String username,
            String email,
            String rawPassword,
            String roleCode
    ) {
        // 参数为空时不做任何写库动作。
        if (username == null
                || username.isBlank()
                || email == null
                || email.isBlank()
                || rawPassword == null
                || rawPassword.isBlank()) {
            return null;
        }

        // 先按用户名精确查重：命中时区分"已是目标角色"与"被其他角色占用"。
        UserDO existingByUsername = baseMapper.selectByUsername(username);
        if (existingByUsername != null) {
            boolean sameActiveRole = roleCode.equals(existingByUsername.getRoleCode())
                    && USER_STATUS_ENABLED.equals(existingByUsername.getStatus())
                    && existingByUsername.getDeletedAt() == null;
            if (sameActiveRole) {
                // 已存在启用且未删除的目标账号：跳过且不覆盖密码。
                // 但历史引导账号可能没有邮箱验证时间，认证服务会因此始终要求验证邮箱、
                // 不下发登录令牌，管理端无法登录；这里只在为空时补写，重复启动无副作用。
                if (existingByUsername.getEmailVerifiedAt() == null) {
                    baseMapper.markBootstrapEmailVerified(existingByUsername.getUserId());
                }
                return null;
            }
            // 禁止通过引导把已被占用的账号自动提权。
            throw new BusinessException(
                    CommonErrorCode.CONFLICT,
                    "引导账号的用户名已被其他账号占用"
            );
        }

        // 再按邮箱精确查重：邮箱被其他账号占用时显式报错。
        // 这里不能静默跳过——邮箱被占会导致引导账号建不出来，
        // 而数据范围授予链的信任根缺失却无人察觉。
        UserDO existingByEmail = baseMapper.selectByEmail(email);
        if (existingByEmail != null) {
            throw new BusinessException(
                    CommonErrorCode.CONFLICT,
                    "引导账号的邮箱已被其他账号占用"
            );
        }

        // 组装引导账号，除角色外与普通注册保持一致。
        UserDO userDO = new UserDO();
        userDO.setUserUuid(java.util.UUID.randomUUID().toString());
        userDO.setUserNo(generateUserNo());
        userDO.setUsername(username);
        userDO.setEmail(email);
        userDO.setRoleCode(roleCode);
        userDO.setBalance(DEFAULT_BALANCE);
        userDO.setPasswordHash(passwordEncoder.encode(rawPassword));
        userDO.setStatus(USER_STATUS_ENABLED);
        userDO.setVersion(0);

        LocalDateTime now = LocalDateTime.now();
        userDO.setCreatedAt(now);
        userDO.setUpdatedAt(now);
        // 引导账号的邮箱来自受信部署配置，无法像自助注册那样收验证码完成验证。
        // 直接标记已验证，否则登录会被认证服务的“邮箱未验证”分支拦截且不下发令牌。
        userDO.setEmailVerifiedAt(now);

        try {
            // 保存引导账号。
            saveWithUserNo(userDO);
        } catch (DuplicateKeyException exception) {
            // 并发引导时由唯一索引兜底，视为账号已存在。
            return null;
        }

        return userDO;
    }

    /**
     * 将用户持久化对象转换为用户基础信息。
     *
     * @param userDO 用户持久化对象
     * @return 用户基础信息
     */
    private UserBasicVO buildUserBasicVO(UserDO userDO) {
        // 只返回用户 ID、用户名和角色编码。
        return UserBasicVO.builder()
                .userId(userDO.getUserId())
                .credentialVersion(userDO.getCredentialVersion())
                .emailVerified(userDO.getEmailVerifiedAt() != null)
                .userUuid(userDO.getUserUuid())
                .userNo(userDO.getUserNo())
                .username(userDO.getUsername())
                .roleCode(userDO.getRoleCode())
                // 注销待生效状态交给认证服务判断：为 true 时不签发正常令牌。
                .deletionPending(userDO.getDeletionEffectiveAt() != null)
                .deletionEffectiveAt(userDO.getDeletionEffectiveAt())
                // 会话失效原因标记：认证服务刷新时凭据版本不一致据此区分「被踢」与「改密」。
                .sessionRevoked(userDO.getSessionsRevokedAt() != null)
                .build();
    }

    /**
     * 唯一索引处理极低概率的并发随机号碰撞；昵称、邮箱冲突仍由调用方处理。
     */
    private void saveWithUserNo(UserDO user) {
        for (int attempt = 0; attempt < 10; attempt++) {
            try {
                if (!save(user)) {
                    throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "账户保存失败，请稍后重试");
                }
                return;
            } catch (DuplicateKeyException exception) {
                if (baseMapper.selectIdByUserNo(user.getUserNo()) == null) throw exception;
                user.setUserNo(generateUserNo());
            }
        }
        throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "暂时无法分配用户号，请稍后重试");
    }

    /**
     * 使用独立随机号，不从内部主键或 UUID 截取；唯一索引作为最终约束。
     */
    private String generateUserNo() {
        for (int attempt = 0; attempt < 20; attempt++) {
            String candidate = Long.toString(USER_NUMBER_RANDOM.nextLong(1_000_000_000L, 10_000_000_000L));
            if (baseMapper.selectIdByUserNo(candidate) == null) return candidate;
        }
        throw new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "暂时无法分配用户号，请稍后重试");
    }
}
