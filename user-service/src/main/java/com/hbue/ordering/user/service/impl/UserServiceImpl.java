package com.hbue.ordering.user.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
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
import com.hbue.ordering.user.mapper.UserMapper;
import com.hbue.ordering.user.model.UserDO;
import com.hbue.ordering.user.service.EmailVerification;
import com.hbue.ordering.user.service.UserDataScopeService;
import com.hbue.ordering.user.service.UserService;
import com.hbue.ordering.user.vo.UserProfileVO;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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

    private final PasswordEncoder passwordEncoder;
    private final EmailVerification emailVerificationService;

    /**
     * 文件客户端，用于头像重置时按内容封禁并删除原文件。
     */
    private final com.hbue.ordering.common.web.media.ManagedFileClient managedFileClient;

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
     * @param passwordEncoder      密码加密器
     * @param userDataScopeService 用户数据范围业务服务
     * @param auditLogger          管理操作审计记录器
     * @param managedFileClient    文件客户端（内容封禁与删除）
     */
    public UserServiceImpl(
            PasswordEncoder passwordEncoder,
            UserDataScopeService userDataScopeService,
            ManagementAuditLogger auditLogger,
            EmailVerification emailVerificationService,
            com.hbue.ordering.user.service.EmailOwnershipService emailOwnership,
            com.hbue.ordering.common.web.media.ManagedFileClient managedFileClient
    ) {
        this.emailOwnership = emailOwnership;
        this.passwordEncoder = passwordEncoder;
        this.userDataScopeService = userDataScopeService;
        this.auditLogger = auditLogger;
        this.emailVerificationService = emailVerificationService;
        this.managedFileClient = managedFileClient;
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
        String name = request == null || request.username() == null ? "" : request.username().trim();
        if (name.length() < 2 || name.length() > 64) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "昵称格式不正确");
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
        if (command == null || command.getUsername() == null || command.getUsername().trim().length() < 2 || command.getUsername().trim().length() > 64
                || command.getPassword() == null || command.getPassword().isBlank() || command.getPassword().length() < 6 || command.getPassword().length() > 64
                || command.getPassword().getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72)
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "昵称或密码格式不正确");
        command.setUsername(command.getUsername().trim());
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
        UserDO userDO = baseMapper.selectByAccountForLogin(
                command.getAccount().trim().toLowerCase(java.util.Locale.ROOT)
        );

        // 用户不存在、已禁用或已删除时统一返回认证失败。
        if (userDO == null
                || !Integer.valueOf(1).equals(userDO.getStatus())
                || userDO.getDeletedAt() != null) {
            throw new BusinessException(
                    CommonErrorCode.UNAUTHORIZED,
                    "账号或密码错误"
            );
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
     * 启用或禁用指定账号。
     *
     * @param operatorId   操作者用户 ID
     * @param targetUserId 目标用户 ID
     * @param status       目标状态：1 启用，0 禁用
     * @throws BusinessException 状态值非法、用户不存在或禁用最后一个启用的系统管理员时抛出
     */
    @Override
    public void updateUserStatus(
            Long operatorId,
            Long targetUserId,
            Integer status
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
                    "账号状态只能是 0（禁用）或 1（启用）"
            );
        }

        // 账号状态变更需要读到已停用账号，因此按"未删除"而不按"启用"查询。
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

        // 硬约束③：禁止禁用最后一个启用的系统管理员，避免"无人可管理"。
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
                        "禁止禁用最后一个启用的系统管理员"
                );
            }
        }

        // 只有通过最后一个管理员保护后才更新状态，并记录操作者及变更前后值。
        UpdateWrapper<UserDO> update = new UpdateWrapper<>();
        update.eq("user_id", targetUserId)
                .set("status", status)
                .set("updated_at", LocalDateTime.now());
        update(null, update);

        auditLogger.record(
                operatorId,
                ACTION_STATUS_UPDATE,
                TARGET_TYPE_USER,
                targetUserId,
                String.valueOf(beforeStatus),
                String.valueOf(status),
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
     * 一键重置指定账号的违规头像。
     *
     * <p>四步处置：按内容封禁并删除原文件（先做——失败时本地尚未清列，可整体重试；
     * 顺序反过来会留下「列清了、内容没封住」的窗口）→ 清空 {@code avatar_file_key}
     * （评论/评价读实时头像，全端展示立即回落默认头像）→ 审计记录原文件键。
     * 条件更新带旧文件键：并发处置时只有一方生效，另一方可见地失败。</p>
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

        // 行锁读取：已停用账号的头像同样在线上挂着，处置不应被停用挡住，因此不筛 status。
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
