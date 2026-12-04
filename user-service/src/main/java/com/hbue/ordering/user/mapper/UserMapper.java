package com.hbue.ordering.user.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hbue.ordering.user.model.UserDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.math.BigDecimal;

/**
 * 用户数据访问接口。
 *
 * <p>负责访问 users 用户表。</p>
 *
 * @author order-system
 * @date 2026-09-20
 */
@Mapper
public interface UserMapper extends BaseMapper<UserDO> {
    @Select("SELECT user_id,email,credential_version FROM users WHERE email=#{email} AND status=1 AND deleted_at IS NULL")
    UserDO selectRecoveryByEmail(@Param("email") String email);

    /**
     * 锁定并读取密码更新所需的凭据行。
     *
     * <p>找回密码与登录态主动改密共用：两者都需要在同一事务内锁定当前密码哈希与
     * 凭据版本，确认没有并发改密后再按版本条件更新，避免后写覆盖前写。</p>
     */
    @Select("""
            SELECT user_id,email,password_hash,credential_version FROM users
            WHERE user_id=#{id} AND status=1 AND deleted_at IS NULL FOR UPDATE
            """)
    UserDO selectPasswordCredentialForUpdate(@Param("id") Long id);

    @Select("SELECT credential_version FROM users WHERE user_uuid=#{uuid} AND status=1 AND deleted_at IS NULL")
    Long selectCredentialVersion(@Param("uuid") String uuid);

    @Update("""
            UPDATE users SET password_hash=#{hash}, credential_version=credential_version+1,
                version=version+1, updated_at=NOW(), sessions_revoked_at=NULL
            WHERE user_id=#{id} AND email=#{email} AND credential_version=#{credentialVersion}
                AND status=1 AND deleted_at IS NULL
            """)
    int resetLoginPassword(@Param("id") Long id, @Param("email") String email,
                           @Param("credentialVersion") long credentialVersion, @Param("hash") String hash);

    /**
     * 内部头像批量查询，仅投影用户标识和文件键。
     */
    @Select("""
            <script>SELECT user_id, avatar_file_key FROM users
            WHERE status = 1 AND deleted_at IS NULL AND user_id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            </script>
            """)
    java.util.List<UserDO> selectAvatars(@Param("ids") java.util.List<Long> ids);

    /**
     * 串行化本人资料修改，避免并发换绑绕过对当前邮箱的核对。
     */
    @Select("SELECT user_id, username, email, password_hash, status, deleted_at FROM users WHERE user_id = #{userId} FOR UPDATE")
    UserDO selectProfileForUpdate(@Param("userId") Long userId);

    /**
     * 管理端处置动作锁定目标账号行。
     *
     * <p>头像/昵称重置在行锁内读取旧值再决定动作。
     * 不筛 status：已封禁账号的头像、昵称同样在线上挂着，处置不应该被封禁挡住。</p>
     *
     * <p>必须投影 {@code role_code}：升级制自动封禁的「最后一个启用的系统管理员」
     * 保护依赖它判断。此前漏投影导致真实链路里该保护被静默跳过（单测 mock 了
     * DO 带角色才通过），2026-12-03 昵称处置改造时修复。</p>
     *
     * <p>同时投影 {@code deletion_effective_at}：注销冷静期内的账号不能再叠加自动封禁，
     * 否则到期匿名化永远无法完成，注销会停在待生效。</p>
     */
    @Select("SELECT user_id, user_uuid, username, avatar_file_key, role_code, status, deleted_at, "
            + "deletion_effective_at FROM users WHERE user_id = #{userId} FOR UPDATE")
    UserDO selectAdministrationForUpdate(@Param("userId") Long userId);

    /**
     * 管理端头像重置：条件带上旧文件键，并发重置时只有一方生效。
     *
     * @return 实际更新的行数；0 表示头像已被并发处置或本来为空
     */
    @Update("UPDATE users SET avatar_file_key = NULL, version = version + 1, updated_at = NOW() WHERE user_id = #{userId} AND avatar_file_key = #{oldFileKey}")
    int clearAvatarFileKey(@Param("userId") Long userId, @Param("oldFileKey") String oldFileKey);

    @Update("""
            UPDATE users SET username = #{username}, version = version + 1, updated_at = NOW()
            WHERE user_id = #{userId} AND status = 1 AND deleted_at IS NULL
            """)
    int updateOwnProfile(@Param("userId") Long userId, @Param("username") String username);

    @Update("""
            UPDATE users SET email = #{email}, email_verified_at = CURRENT_TIMESTAMP, version = version + 1, updated_at = NOW()
            WHERE user_id = #{userId} AND status = 1 AND deleted_at IS NULL
            """)
    int updateOwnEmail(@Param("userId") Long userId, @Param("email") String email);

    @Select("SELECT user_id FROM users WHERE user_uuid = #{userUuid} AND status = 1 AND deleted_at IS NULL")
    Long selectIdByUuid(@Param("userUuid") String userUuid);

    /**
     * 查询所有启用且未删除的系统管理员，作为举报通知的接收人。
     *
     * <p>没有管理员时举报流程必须失败：消息是举报闭环的一部分，静默成功会让举报石沉大海。</p>
     *
     * @return 系统管理员内部 ID 列表
     */
    @Select("SELECT user_id FROM users WHERE role_code = 'SYSTEM_ADMIN' AND status = 1 AND deleted_at IS NULL")
    java.util.List<Long> selectActiveSystemAdminIds();

    /**
     * 释放单个已到期的封禁：登录/令牌刷新路径的惰性解封（违规处置方案 §2.3）。
     *
     * <p>条件同时要求 {@code status=0}、截止时间非空且已到期（以数据库服务器时间
     * NOW() 为准，不信任应用服务器时钟），可安全重试：未到期、已永久封禁或已被
     * 并发释放时返回 0，调用方不报错。定时解封扫描明确不做，本方法是唯一自动解封通道。</p>
     *
     * @param userId 用户 ID
     * @return 实际更新的行数；0 表示封禁未到期或已被并发处理
     */
    @Update("""
            UPDATE users
            SET status = 1, banned_until = NULL, version = version + 1, updated_at = NOW()
            WHERE user_id = #{userId}
              AND status = 0
              AND banned_until IS NOT NULL
              AND banned_until <= NOW()
            """)
    int releaseExpiredBan(@Param("userId") Long userId);

    @Select("SELECT user_id FROM users WHERE user_uuid = #{userUuid} AND deleted_at IS NULL")
    Long selectExistingIdByUuid(@Param("userUuid") String userUuid);

    /**
     * 充值串行化同一用户的余额变动，锁内检查重复请求及余额上限。
     */
    @Select("""
            SELECT user_id, user_uuid, user_no, credential_version, email_verified_at, balance, pay_password_hash, status, deleted_at
            FROM users WHERE user_id = #{userId} AND deleted_at IS NULL FOR UPDATE
            """)
    UserDO selectBalanceForUpdate(@Param("userId") Long userId);

    /**
     * 退款重试锁定原账户，包括已停用或软删除账户，用于确认已提交的历史入账事实。
     * 此查询不授权新增入账；Service在幂等命中后才返回，否则仍拒绝停用/已删除账户。
     */
    @Select("SELECT user_id,balance,status,deleted_at FROM users WHERE user_id=#{userId} FOR UPDATE")
    UserDO selectRefundAccountForUpdate(@Param("userId") Long userId);

    /**
     * 充值与消费共用同一余额行；原子累加，不覆盖并发扣款结果。
     */
    @Update("""
            UPDATE users SET balance = balance + #{amount}, version = version + 1, updated_at = NOW()
            WHERE user_id = #{userId} AND status = 1 AND deleted_at IS NULL
              AND balance <= 99999999.99 - #{amount}
            """)
    int creditBalance(@Param("userId") Long userId, @Param("amount") BigDecimal amount);

    @Select("SELECT user_id FROM users WHERE user_no = #{userNo}")
    Long selectIdByUserNo(@Param("userNo") String userNo);

    /**
     * 本人资料的字段白名单，不查询密码和支付凭据。
     */
    @Select("""
            SELECT user_id, user_uuid, user_no, credential_version, email_verified_at, username, role_code, email, avatar_file_key, created_at, status
            FROM users WHERE user_id = #{userId} AND status = 1 AND deleted_at IS NULL
            """)
    UserDO selectOwnProfile(@Param("userId") Long userId);

    /**
     * 查询正常且未删除的用户。
     *
     * @param userId 用户 ID
     * @param status 用户状态
     * @return 用户持久化对象
     */
    @Select("""
            SELECT
                user_id,
                user_uuid, user_no, credential_version, email_verified_at,
                username,
                role_code,
                email,
                balance,
                password_hash,
                avatar_file_key,
                status,
                version,
                sessions_revoked_at,
                created_at,
                updated_at,
                deleted_at,
                deletion_effective_at
            FROM users
            WHERE user_id = #{userId}
              AND status = #{status}
              AND deleted_at IS NULL
            """)
    UserDO selectAvailableById(
            @Param("userId") Long userId,
            @Param("status") Integer status
    );

    /**
     * 按用户名精确查询用户。
     *
     * <p>注册查重与引导流程共用：注册必须逐字段查，才能把冲突告诉学生是昵称还是邮箱；
     * {@code username OR email} 的合并查询无法区分是哪一栏命中，已随该需求一并删除。</p>
     *
     * @param username 用户名
     * @return 用户持久化对象，不存在时返回 null
     */
    @Select("""
            SELECT
                user_id,
                user_uuid, user_no, credential_version, email_verified_at,
                username,
                role_code,
                email,
                status,
                deleted_at
            FROM users
            WHERE username = #{username}
            LIMIT 1
            """)
    UserDO selectByUsername(@Param("username") String username);

    /**
     * 为引导创建的管理员账号补写邮箱验证时间。
     *
     * <p>引导账号的邮箱来自部署配置，无法走用户端“收验证码证明邮箱归属”的流程。
     * 历史库中这类账号的 {@code email_verified_at} 可能为空，认证服务会一直返回
     * “需要验证邮箱”且不下发登录令牌，导致管理端无法登录。</p>
     *
     * <p>只在验证时间为空时写入，重复执行无副作用，也不会覆盖用户后续的真实验证时间；
     * 账号已删除时同样不处理，避免给无效账号补状态。</p>
     *
     * @param userId 用户主键
     * @return 受影响行数，0 表示账号不存在、已删除或已有验证时间
     */
    @Update("""
            UPDATE users
            SET email_verified_at = CURRENT_TIMESTAMP
            WHERE user_id = #{userId}
              AND deleted_at IS NULL
              AND email_verified_at IS NULL
            """)
    int markBootstrapEmailVerified(@Param("userId") Long userId);

    /**
     * 按邮箱精确查询用户。
     *
     * <p>引导流程用它判断邮箱是否已被其他账号占用：被占用时必须显式报错，
     * 不能让引导账号静默缺失（否则数据范围授予链的信任根建不出来却无人察觉）。</p>
     *
     * @param email 注册邮箱
     * @return 用户持久化对象，不存在时返回 null
     */
    @Select("""
            SELECT
                user_id,
                user_uuid, user_no, credential_version, email_verified_at,
                username,
                role_code,
                email,
                status,
                deleted_at
            FROM users
            WHERE email = #{email}
            LIMIT 1
            """)
    UserDO selectByEmail(@Param("email") String email);

    /**
     * 按邮箱读取待激活的邀请账号。
     *
     * <p>只返回启用、未删除且邮箱尚未验证的账号：已激活账号不应再进入激活流程，
     * 停用或已注销账号也不允许通过激活绕过账号状态。查询条件与激活更新同口径，
     * 避免「能查到却写不进去」的中间态。</p>
     *
     * @param email 已规范化的邮箱
     * @return 待激活账号；不存在或已激活时返回 null
     */
    @Select("""
            SELECT user_id, user_uuid, user_no, username, role_code, email,
                   credential_version, email_verified_at, status
            FROM users
            WHERE email = #{email} AND status = 1 AND deleted_at IS NULL
              AND email_verified_at IS NULL
            LIMIT 1
            """)
    UserDO selectActivationTargetByEmail(@Param("email") String email);

    /**
     * 按用户 ID 读取待激活的邀请账号，供管理员重新生成开通链接使用。
     *
     * @param userId 用户主键
     * @return 待激活账号；不存在、已停用、已删除或已激活时返回 null
     */
    @Select("""
            SELECT user_id, user_uuid, user_no, username, role_code, email,
                   credential_version, email_verified_at, status
            FROM users
            WHERE user_id = #{userId} AND status = 1 AND deleted_at IS NULL
              AND email_verified_at IS NULL
            """)
    UserDO selectActivationTargetById(@Param("userId") Long userId);

    /**
     * 激活邀请账号：写入本人设置的密码并标记邮箱已验证。
     *
     * <p>条件更新同时带上邮箱、凭据版本与「尚未验证」三个条件：
     * 邮箱或版本在激活过程中被改动时拒绝旧凭据；已激活账号重复提交时影响 0 行，
     * 由调用方返回明确提示。激活同时递增凭据版本，使可能存在的旧会话立即失效。</p>
     *
     * @param id                用户主键
     * @param email             被邀请邮箱
     * @param credentialVersion 签发凭据时的凭据版本
     * @param hash              新密码哈希
     * @return 受影响行数；0 表示账号状态、邮箱或版本已变化，或已经激活
     */
    @Update("""
            UPDATE users
            SET password_hash = #{hash},
                email_verified_at = CURRENT_TIMESTAMP,
                credential_version = credential_version + 1,
                version = version + 1,
                updated_at = NOW()
            WHERE user_id = #{id} AND email = #{email}
              AND credential_version = #{credentialVersion}
              AND status = 1 AND deleted_at IS NULL
              AND email_verified_at IS NULL
            """)
    int activateInvitedAccount(@Param("id") Long id,
                               @Param("email") String email,
                               @Param("credentialVersion") long credentialVersion,
                               @Param("hash") String hash);

    /**
     * 按用户 ID 查询未删除的用户（不限制状态）。
     *
     * <p>账号启用/禁用需要读到一个已停用账号才能把它重新启用，
     * 因此这里不能复用 {@link #selectAvailableById(Long, Integer)}（它只返回启用账号）。</p>
     *
     * @param userId 用户 ID
     * @return 用户持久化对象，不存在或已删除时返回 null
     */
    @Select("""
            SELECT
                user_id,
                user_uuid, user_no, credential_version, email_verified_at,
                username,
                role_code,
                email,
                status,
                deleted_at,
                deletion_effective_at
            FROM users
            WHERE user_id = #{userId}
              AND deleted_at IS NULL
            """)
    UserDO selectNotDeletedById(@Param("userId") Long userId);

    /**
     * 按永久用户号或邮箱查询登录用户。
     * 用户号使用 ASCII 二进制排序，参数按字节比较以兼容含非 ASCII 字符的邮箱输入。
     *
     * @param account 用户号或邮箱
     * @return 用户持久化对象
     */
    @Select("""
            SELECT
                user_id,
                user_uuid, user_no, credential_version, email_verified_at,
                username,
                role_code,
                password_hash,
                status,
                deleted_at,
                deletion_effective_at
            FROM users
            WHERE (user_no = CAST(#{account} AS BINARY) OR email = #{account})
            LIMIT 1
            """)
    UserDO selectByAccountForLogin(
            @Param("account") String account
    );

    /**
     * 按用户 ID 查询未删除账号的余额与支付密码。
     *
     * <p>余额属于敏感信息，查询接口与扣款接口都用它读取当前余额，
     * 调用方必须自行校验账号状态。</p>
     *
     * @param userId 用户 ID
     * @return 用户持久化对象，不存在或已删除时返回 null
     */
    @Select("""
            SELECT
                user_id,
                user_uuid, user_no, credential_version, email_verified_at,
                balance,
                pay_password_hash,
                status,
                deleted_at
            FROM users
            WHERE user_id = #{userId}
              AND deleted_at IS NULL
            """)
    UserDO selectBalanceById(@Param("userId") Long userId);

    /**
     * 按用户 ID 查询未删除账号的登录密码与支付密码哈希。
     *
     * <p>仅供设置/修改支付密码时校验凭据使用，返回值绝不对外暴露。</p>
     *
     * @param userId 用户 ID
     * @return 用户持久化对象，不存在或已删除时返回 null
     */
    @Select("""
            SELECT
                user_id,
                user_uuid, user_no, credential_version, email_verified_at,
                password_hash,
                pay_password_hash,
                status,
                deleted_at
            FROM users
            WHERE user_id = #{userId}
              AND deleted_at IS NULL
            """)
    UserDO selectPasswordsById(@Param("userId") Long userId);

    /**
     * 条件扣减余额。
     *
     * <p>把"余额充足"写进 WHERE 条件并由数据库原子求值，防止并发下超扣；
     * 返回 0 表示余额不足或账号不可用，调用方需回查区分。</p>
     *
     * @param userId 用户 ID
     * @param amount 扣款金额，必须为正数
     * @return 受影响行数，1 表示扣款成功
     */
    @Update("""
            UPDATE users
            SET balance = balance - #{amount},
                version = version + 1,
                updated_at = NOW()
            WHERE user_id = #{userId}
              AND status = 1
              AND deleted_at IS NULL
              AND balance >= #{amount}
            """)
    int deductBalance(
            @Param("userId") Long userId,
            @Param("amount") BigDecimal amount
    );

    /**
     * 设置或修改支付密码哈希。
     *
     * @param userId          用户 ID
     * @param payPasswordHash 支付密码哈希
     * @return 受影响行数，1 表示写入成功
     */
    @Update("""
            UPDATE users
            SET pay_password_hash = #{payPasswordHash},
                version = version + 1,
                updated_at = NOW()
            WHERE user_id = #{userId}
              AND deleted_at IS NULL
            """)
    int updatePayPassword(
            @Param("userId") Long userId,
            @Param("payPasswordHash") String payPasswordHash
    );

    @Select("SELECT user_id,email,password_hash,pay_password_hash,credential_version,status,deleted_at FROM users WHERE user_id=#{id}")
    UserDO selectPayPasswordRecovery(@Param("id") Long id);

    @Select("SELECT user_id,email,password_hash,pay_password_hash,credential_version,status,deleted_at FROM users WHERE user_id=#{id} FOR UPDATE")
    UserDO selectPayPasswordRecoveryForUpdate(@Param("id") Long id);

    @Select("SELECT (email_verified_at IS NOT NULL) FROM users WHERE user_uuid=#{uuid} AND status=1 AND deleted_at IS NULL")
    Boolean selectEmailVerified(@Param("uuid") String uuid);

    @Select("SELECT user_id,email,email_verified_at,password_hash,credential_version,role_code,status,deleted_at FROM users WHERE user_id=#{id}")
    UserDO selectEmailEnrollment(@Param("id") Long id);

    @Select("SELECT user_id,email,email_verified_at,password_hash,credential_version,role_code,status,deleted_at FROM users WHERE user_id=#{id} FOR UPDATE")
    UserDO selectEmailEnrollmentForUpdate(@Param("id") Long id);

    @Update("""
            UPDATE users SET email=#{email},email_verified_at=CURRENT_TIMESTAMP,
              credential_version=credential_version+1,version=version+1,updated_at=CURRENT_TIMESTAMP,
              sessions_revoked_at=NULL
            WHERE user_id=#{id} AND email_verified_at IS NULL AND status=1 AND deleted_at IS NULL
            """)
    int completeEmailEnrollment(@Param("id") Long id, @Param("email") String email);

    /**
     * 读取账号注销资格判断所需字段（不加锁）。
     *
     * <p>用于资格查询、发送验证码和签发撤回令牌等只读场景。包含邮箱、余额与注销三字段，
     * 但绝不返回给客户端；真正提交注销和到期处理必须改用
     * {@link #selectAccountDeletionStateForUpdate(Long)} 串行化并发。</p>
     *
     * @param userId 用户 ID
     * @return 未软删除用户；不存在时返回 null
     */
    @Select("""
            SELECT
                user_id, user_uuid, user_no, email, email_verified_at,
                balance, role_code, status, version, credential_version,
                deleted_at, deletion_requested_at, deletion_effective_at, deletion_reminded_at
            FROM users
            WHERE user_id = #{userId} AND deleted_at IS NULL
            """)
    UserDO selectAccountDeletionState(@Param("userId") Long userId);

    /**
     * 锁定并读取账号注销状态。
     *
     * <p>提交、撤回和到期匿名化都在同一行锁内完成：先确认没有并发的注销/撤回操作，
     * 再按条件更新，避免两个请求互相覆盖冷静期或把已匿名化账号再次处理。</p>
     *
     * @param userId 用户 ID
     * @return 未软删除用户；不存在时返回 null
     */
    @Select("""
            SELECT
                user_id, user_uuid, user_no, email, email_verified_at,
                balance, role_code, status, version, credential_version,
                deleted_at, deletion_requested_at, deletion_effective_at, deletion_reminded_at
            FROM users
            WHERE user_id = #{userId} AND deleted_at IS NULL
            FOR UPDATE
            """)
    UserDO selectAccountDeletionStateForUpdate(@Param("userId") Long userId);

    /**
     * 写入注销申请并递增凭据版本。
     *
     * <p>仅当账号仍启用且没有待生效申请时更新；credential_version 递增使刷新令牌
     * 无法继续续期，提交请求携带的访问令牌由服务层同步写入黑名单。并发提交只有第一个
     * 请求能写入，其余请求由调用方回读已存在的生效时间并返回相同结果。</p>
     *
     * @param userId      用户 ID
     * @param requestedAt 申请时间
     * @param effectiveAt 生效时间
     * @return 受影响行数，1 表示本次写入成功
     */
    @Update("""
            UPDATE users
            SET deletion_requested_at = #{requestedAt},
                deletion_effective_at = #{effectiveAt},
                deletion_reminded_at = NULL,
                credential_version = credential_version + 1,
                version = version + 1,
                sessions_revoked_at = NULL,
                updated_at = NOW()
            WHERE user_id = #{userId}
              AND status = 1
              AND deleted_at IS NULL
              AND deletion_effective_at IS NULL
            """)
    int applyAccountDeletion(
            @Param("userId") Long userId,
            @Param("requestedAt") java.time.LocalDateTime requestedAt,
            @Param("effectiveAt") java.time.LocalDateTime effectiveAt
    );

    /**
     * 违规昵称处置的条件改名（方案 §5.2 第 5 步）。
     *
     * <p>带 {@code username = :old} 的乐观条件：行锁读校验之后、本更新之前，
     * 若发生并发处置（另一管理员先改了名），影响 0 行，调用方转 409
     * 「昵称已被并发处置」。只有一方生效，双方结果都可见、可解释。</p>
     *
     * <p>刻意不走本人改昵称的校验：处置名是固定的「违规昵称#16位hex」，
     * 原昵称已单独收进黑名单；复用本人校验只会自相矛盾（方案 §5/D5）。</p>
     *
     * @param userId  目标用户 ID
     * @param oldName 处置前的昵称（乐观条件，必须与行锁读到的值一致）
     * @param newName 处置后的昵称（固定「违规昵称#16位标记」，由服务端生成）
     * @return 受影响行数，1 表示本次处置生效
     */
    @Update("""
            UPDATE users
            SET username = #{newName},
                updated_at = NOW()
            WHERE user_id = #{userId}
              AND username = #{oldName}
            """)
    int resetNickname(@Param("userId") Long userId,
                      @Param("oldName") String oldName,
                      @Param("newName") String newName);

    /**
     * 昵称处置后的令牌作废：递增凭据版本并写入「被踢」标记（方案 §5.2 第 6 步/D4）。
     *
     * <p>昵称随 JWT 的 {@code username} 声明下发，评论/评价发布时从令牌取值落快照；
     * 不作废旧令牌，手上的旧访问令牌在剩余有效期内仍能以旧昵称发言（最长 30 分钟）。
     * 递增版本让两类令牌一起失效：资源服务按版本比对拒绝存量 Access Token，
     * 认证服务刷新时版本不一致拒绝续期。</p>
     *
     * <p>{@code sessions_revoked_at} 必须一起写：认证服务刷新时凭据版本不一致，
     * 靠「该标记存在」区分被管理员下线与密码重置，返回准确的客户端提示文案。
     * 不能复用改角色的那条 UPDATE——那条会清空本标记。</p>
     *
     * @param userId 目标用户 ID
     * @return 受影响行数
     */
    @Update("""
            UPDATE users
            SET credential_version = credential_version + 1,
                sessions_revoked_at = NOW(),
                updated_at = NOW()
            WHERE user_id = #{userId}
            """)
    int revokeSessionsAfterNicknameReset(@Param("userId") Long userId);

    /**
     * 撤回待生效的注销申请。
     *
     * <p>只在申请仍存在且未软删除时清空注销字段；已到期的账号由调用方先拒绝撤回，
     * 避免与到期匿名化竞争时把将要删除的账号恢复为正常状态。</p>
     *
     * @param userId 用户 ID
     * @return 受影响行数，1 表示撤回成功
     */
    @Update("""
            UPDATE users
            SET deletion_requested_at = NULL,
                deletion_effective_at = NULL,
                deletion_reminded_at = NULL,
                version = version + 1,
                updated_at = NOW()
            WHERE user_id = #{userId}
              AND deleted_at IS NULL
              AND deletion_effective_at IS NOT NULL
            """)
    int clearAccountDeletion(@Param("userId") Long userId);

    /**
     * 查询已到生效时间、尚未匿名化的注销账号。
     *
     * <p>使用 deletion_effective_at 单列索引并按时间升序，单批最多返回 limit 条，
     * 让到期任务的处理量有界；已软删除账号不再重复返回。</p>
     *
     * @param now   当前时间
     * @param limit 单批最大数量
     * @return 用户 ID 列表
     */
    @Select("""
            SELECT user_id FROM users
            WHERE deletion_effective_at IS NOT NULL
              AND deletion_effective_at <= #{now}
              AND deleted_at IS NULL
            ORDER BY deletion_effective_at
            LIMIT #{limit}
            """)
    java.util.List<Long> selectDueDeletionIds(
            @Param("now") java.time.LocalDateTime now,
            @Param("limit") int limit
    );

    /**
     * 查询即将在提醒窗口内生效、尚未提醒过的注销账号。
     *
     * <p>提醒窗口由调用方按“生效时间减提前量”计算；deletion_reminded_at 为空避免重复提醒。</p>
     *
     * @param now          当前时间
     * @param remindBefore 提醒窗口上界
     * @param limit        单批最大数量
     * @return 用户 ID 列表
     */
    @Select("""
            SELECT user_id FROM users
            WHERE deletion_effective_at IS NOT NULL
              AND deletion_effective_at > #{now}
              AND deletion_effective_at <= #{remindBefore}
              AND deletion_reminded_at IS NULL
              AND deleted_at IS NULL
            ORDER BY deletion_effective_at
            LIMIT #{limit}
            """)
    java.util.List<Long> selectDeletionReminderIds(
            @Param("now") java.time.LocalDateTime now,
            @Param("remindBefore") java.time.LocalDateTime remindBefore,
            @Param("limit") int limit
    );

    /**
     * 抢占注销提醒权。
     *
     * <p>条件更新 deletion_reminded_at 为空的行；多实例同时扫描时只有更新成功的实例
     * 发送邮件，失败实例直接跳过，不做重试抢占。</p>
     *
     * @param userId     用户 ID
     * @param remindedAt 提醒发送时间
     * @return 受影响行数，1 表示当前实例获得提醒权
     */
    @Update("""
            UPDATE users
            SET deletion_reminded_at = #{remindedAt}, version = version + 1, updated_at = NOW()
            WHERE user_id = #{userId}
              AND deletion_reminded_at IS NULL
              AND deletion_effective_at IS NOT NULL
              AND deleted_at IS NULL
            """)
    int markDeletionReminded(
            @Param("userId") Long userId,
            @Param("remindedAt") java.time.LocalDateTime remindedAt
    );

    /**
     * 注销生效：账号匿名化并停止使用。
     *
     * <p>邮箱与邮箱验证时间释放为 NULL，以便本人日后用同一邮箱重新注册；用户名替换为
     * 不可识别的占位值；密码替换为随机哈希，防止旧密码再次匹配。user_no 与 user_uuid
     * 保留不复用，订单、退款、余额流水和工单仍按原主键关联。status=0 与 deleted_at
     * 同时写入，使登录、令牌刷新和用户查询统一拒绝该账号。</p>
     *
     * @param userId       用户 ID
     * @param username     匿名化后的用户名
     * @param passwordHash 随机生成的密码哈希
     * @param deletedAt    注销完成时间
     * @return 受影响行数，1 表示匿名化成功
     */
    @Update("""
            UPDATE users
            SET username = #{username},
                email = NULL,
                email_verified_at = NULL,
                avatar_file_key = NULL,
                password_hash = #{passwordHash},
                balance = 0,
                status = 0,
                deleted_at = #{deletedAt},
                credential_version = credential_version + 1,
                version = version + 1,
                sessions_revoked_at = NULL,
                updated_at = NOW()
            WHERE user_id = #{userId}
              AND status = 1
              AND deleted_at IS NULL
            """)
    int anonymizeAccount(
            @Param("userId") Long userId,
            @Param("username") String username,
            @Param("passwordHash") String passwordHash,
            @Param("deletedAt") java.time.LocalDateTime deletedAt
    );

    /**
     * 系统管理员账号目录的游标分页查询。
     *
     * <p>只读取账号摘要字段，不查询密码、支付密码和完整邮箱等敏感列；已软删除账号
     * 不进入结果集。排序固定为 {@code user_id DESC}，游标使用上一页末条的
     * {@code user_id}，配合“多取一条”判断是否还有下一页，避免翻页期间新增账号造成
     * 重复或漏项。空筛选条件由动态 SQL 跳过，关键词同时匹配用户名、邮箱和完整用户号。</p>
     *
     * @param pattern  已转义并加前后通配符的关键词匹配串；null 表示不按关键词筛选
     * @param keyword  去空格后的原始关键词，用于用户号精确匹配；与 pattern 同时为 null
     * @param userUuid 账号对外标识精确筛选；null 表示不限，用于从其它管理页跳转定位单个账号
     * @param roleCode 角色编码精确筛选；null 表示不限
     * @param status   账号状态精确筛选；null 表示不限
     * @param beforeId 上一页末条主键，查询比它更小的记录；null 表示第一页
     * @param limit    Service 已限制的取数上限，包含用于判断 hasMore 的额外一条
     * @return 按主键倒序排列的账号记录，最多 limit 条
     */
    @Select("""
            <script>
            SELECT
                user_id, user_uuid, user_no, username, role_code, email,
                email_verified_at, status, banned_until, deletion_effective_at, created_at
            FROM users
            WHERE deleted_at IS NULL
            <if test="userUuid != null">AND user_uuid = #{userUuid}</if>
            <if test="roleCode != null">AND role_code = #{roleCode}</if>
            <if test="status != null">AND status = #{status}</if>
            <if test="pattern != null">
                AND (
                    username LIKE #{pattern} ESCAPE '!'
                    OR email LIKE #{pattern} ESCAPE '!'
                    OR user_no = #{keyword}
                )
            </if>
            <if test="beforeId != null">AND user_id &lt; #{beforeId}</if>
            ORDER BY user_id DESC
            LIMIT #{limit}
            </script>
            """)
    java.util.List<UserDO> selectAdminDirectoryPage(
            @Param("pattern") String pattern,
            @Param("keyword") String keyword,
            @Param("userUuid") String userUuid,
            @Param("roleCode") String roleCode,
            @Param("status") Integer status,
            @Param("beforeId") Long beforeId,
            @Param("limit") int limit
    );

    /**
     * 按对外标识批量读取账号摘要列。
     *
     * <p>供管理员勾选导出与流水导出使用：账号集合完全来自操作者在页面上勾选的结果，
     * 顺序由业务层按勾选顺序重排，SQL 不承诺返回顺序。只排除已软删除账号——封禁账号
     * 仍需能导出其资料与流水，处理申诉时正需要这些数据；因此这里不能复用只查启用账号的
     * {@code selectIdByUuid}。</p>
     *
     * <p>投影字段与 {@link #selectAdminDirectoryPage} 保持一致，保证导出与列表使用同一套
     * 脱敏转换。调用方必须先限制集合大小并去重，避免生成超长 IN 语句。</p>
     *
     * @param userUuids 已去重的账号对外标识集合
     * @return 未软删除的账号记录；不存在或已注销的标识不会出现在结果中
     */
    @Select("""
            <script>
            SELECT
                user_id, user_uuid, user_no, username, role_code, email,
                email_verified_at, status, banned_until, deletion_effective_at, created_at
            FROM users
            WHERE deleted_at IS NULL
              AND user_uuid IN
              <foreach collection="userUuids" item="uuid" open="(" separator="," close=")">#{uuid}</foreach>
            </script>
            """)
    java.util.List<UserDO> selectAdminDirectoryByUuids(
            @Param("userUuids") java.util.List<String> userUuids
    );

    /**
     * 按角色读取未注销账号的内部编号，供管理员群发站内信解析收件人。
     *
     * <p>只排除已软删除账号：封禁账号仍可能需要接收平台正式告知（例如账号处置说明），
     * 因此这里不能复用只查启用账号的管理员编号查询。角色编码由业务层按枚举校验，
     * SQL 只做等值匹配，不拼接客户端输入。</p>
     *
     * @param roleCode 角色编码，必须是 RoleCode 中已定义的值
     * @return 收件人内部编号；没有匹配账号时返回空列表
     */
    @Select("SELECT user_id FROM users WHERE deleted_at IS NULL AND role_code = #{roleCode}")
    java.util.List<Long> selectActiveIdsByRole(@Param("roleCode") String roleCode);

    /**
     * 按角色与状态统计未软删除账号数量。
     *
     * <p>账号概览需要总数、启用、封禁、管理角色与角色分布五个口径，用一次
     * {@code GROUP BY role_code, status} 取回全部组合再在业务层累加，避免为
     * 每个指标各发一条 COUNT 查询。口径与账号目录列表一致：已软删除账号
     * （{@code deleted_at} 非空）不计入，状态只区分 1 启用与 0 封禁。</p>
     *
     * @return 角色与状态组合的计数行；没有账号时返回空列表
     */
    @Select("""
            SELECT role_code, status, COUNT(*) AS total
            FROM users
            WHERE deleted_at IS NULL
            GROUP BY role_code, status
            """)
    java.util.List<com.hbue.ordering.user.model.UserRoleStatusCountDO>
            countDirectoryByRoleAndStatus();

    /**
     * 统计指定起始时间之后的每日新增账号。
     *
     * <p>按注册日期分组返回，没有新增的日期不会出现在结果中，由业务层补齐；
     * 只统计未软删除账号。日期格式化放在数据库端，避免应用服务器与数据库
     * 时区不一致时把跨日账号算到错误的一天。</p>
     *
     * @param from 统计起点（含），通常为 6 天前零点
     * @return 日期与新增数量，按日期升序；没有新增时返回空列表
     */
    @Select("""
            SELECT DATE_FORMAT(created_at, '%Y-%m-%d') AS day, COUNT(*) AS total
            FROM users
            WHERE deleted_at IS NULL AND created_at >= #{from}
            GROUP BY DATE_FORMAT(created_at, '%Y-%m-%d')
            ORDER BY day
            """)
    java.util.List<com.hbue.ordering.user.model.UserDailyNewCountDO>
            countDailyNewSince(@Param("from") java.time.LocalDateTime from);

    /**
     * 持有全平台范围的总经理检索可授予数据范围的候选账号。
     *
     * <p>与账号目录的区别是只返回可持有数据范围的业务角色：档口负责人、餐厅经理、
     * 总经理。顾客没有业务数据，系统管理员按职责分离不参与业务范围，二者即使存在
     * 历史范围记录也不应继续出现在授予候选列表中。</p>
     *
     * <p>排序与游标语义与 {@link #selectAdminDirectoryPage} 一致，保证翻页稳定。</p>
     *
     * @param roleCodes 允许成为范围目标的角色编码集合，由 Service 以常量传入
     * @param pattern   已转义并加前后通配符的关键词匹配串；null 表示不按关键词筛选
     * @param keyword   去空格后的原始关键词，用于用户号精确匹配
     * @param beforeId  上一页末条主键；null 表示第一页
     * @param limit     Service 已限制的取数上限，包含用于判断 hasMore 的额外一条
     * @return 按主键倒序排列的候选账号记录，最多 limit 条
     */
    @Select("""
            <script>
            SELECT
                user_id, user_uuid, user_no, username, role_code, email,
                email_verified_at, status, banned_until, created_at
            FROM users
            WHERE deleted_at IS NULL
              AND role_code IN
              <foreach collection="roleCodes" item="roleCode" open="(" separator="," close=")">#{roleCode}</foreach>
            <if test="pattern != null">
                AND (
                    username LIKE #{pattern} ESCAPE '!'
                    OR email LIKE #{pattern} ESCAPE '!'
                    OR user_no = #{keyword}
                )
            </if>
            <if test="beforeId != null">AND user_id &lt; #{beforeId}</if>
            ORDER BY user_id DESC
            LIMIT #{limit}
            </script>
            """)
    java.util.List<UserDO> selectScopeCandidatePage(
            @Param("roleCodes") java.util.List<String> roleCodes,
            @Param("pattern") String pattern,
            @Param("keyword") String keyword,
            @Param("beforeId") Long beforeId,
            @Param("limit") int limit
    );

    /**
     * 餐厅经理的候选账号游标分页查询。
     *
     * <p>只返回“已持有本餐厅或其下属档口范围”的账号：通过 {@code EXISTS} 子查询
     * 匹配 {@code user_data_scopes}，范围集合完全来自操作者的范围快照，不接受客户端
     * 传入。调用方必须保证餐厅集合与档口集合至少一个非空；两者都为空时不应执行本查询，
     * 否则会退化为全表扫描并产生空授权集合。</p>
     *
     * <p>结果同样限制在可持有数据范围的业务角色内，避免历史遗留的顾客或系统管理员
     * 范围记录把无关账号带回候选列表。</p>
     *
     * <p>排序与游标语义与 {@link #selectAdminDirectoryPage} 一致，保证翻页稳定。</p>
     *
     * @param roleCodes     允许成为范围目标的角色编码集合，由 Service 以常量传入
     * @param restaurantIds 操作者持有的餐厅范围；空集合表示没有餐厅范围
     * @param windowIds     操作者持有的档口范围；空集合表示没有档口范围
     * @param pattern       已转义并加前后通配符的关键词匹配串；null 表示不按关键词筛选
     * @param keyword       去空格后的原始关键词，用于用户号精确匹配
     * @param beforeId      上一页末条主键；null 表示第一页
     * @param limit         Service 已限制的取数上限，包含用于判断 hasMore 的额外一条
     * @return 按主键倒序排列的候选账号记录，最多 limit 条
     */
    @Select("""
            <script>
            SELECT
                u.user_id, u.user_uuid, u.user_no, u.username, u.role_code, u.email,
                u.email_verified_at, u.status, u.banned_until, u.created_at
            FROM users u
            WHERE u.deleted_at IS NULL
              AND u.role_code IN
              <foreach collection="roleCodes" item="roleCode" open="(" separator="," close=")">#{roleCode}</foreach>
              AND EXISTS (
                  SELECT 1 FROM user_data_scopes s
                  WHERE s.user_id = u.user_id
                    AND (
                        <trim prefixOverrides="OR ">
                        <if test="restaurantIds != null and restaurantIds.size() > 0">
                            (s.scope_type = 'RESTAURANT' AND s.scope_ref IN
                            <foreach collection="restaurantIds" item="rid" open="(" separator="," close=")">#{rid}</foreach>)
                        </if>
                        <if test="windowIds != null and windowIds.size() > 0">
                            OR (s.scope_type = 'WINDOW' AND s.scope_ref IN
                            <foreach collection="windowIds" item="wid" open="(" separator="," close=")">#{wid}</foreach>)
                        </if>
                        </trim>
                    )
              )
            <if test="pattern != null">
                AND (
                    u.username LIKE #{pattern} ESCAPE '!'
                    OR u.email LIKE #{pattern} ESCAPE '!'
                    OR u.user_no = #{keyword}
                )
            </if>
            <if test="beforeId != null">AND u.user_id &lt; #{beforeId}</if>
            ORDER BY u.user_id DESC
            LIMIT #{limit}
            </script>
            """)
    java.util.List<UserDO> selectScopedUserCandidates(
            @Param("roleCodes") java.util.List<String> roleCodes,
            @Param("restaurantIds") java.util.List<Long> restaurantIds,
            @Param("windowIds") java.util.List<Long> windowIds,
            @Param("pattern") String pattern,
            @Param("keyword") String keyword,
            @Param("beforeId") Long beforeId,
            @Param("limit") int limit
    );

    /**
     * 按用户号、用户名或邮箱为批量导入匹配账号。
     *
     * <p>批量导入只更新已有账号，不创建新账号。同一段文本可能既是 A 的用户名、
     * 又是 B 的邮箱，因此最多取两条用于识别歧义；调用方看到两条时必须拒绝该行，
     * 让管理员改用唯一的用户号，而不是替用户猜一个目标。</p>
     *
     * <p>这里不按状态过滤：封禁账号也要能匹配到，才能整理解封；已软删除账号
     * 由调用方依据 {@code deleted_at} 单独拒绝，避免操作到已注销身份；注销处理中
     * 的账号也由调用方依据 {@code deletion_requested_at} 拒绝。</p>
     *
     * @param identifier 用户号、用户名或邮箱
     * @return 0～2 条匹配记录；没有匹配时返回空列表
     */
    @Select("""
            SELECT
                user_id,
                user_uuid, user_no, username, role_code, email,
                status, banned_until, deleted_at, deletion_requested_at
            FROM users
            WHERE user_no = CAST(#{identifier} AS BINARY)
               OR username = #{identifier}
               OR email = #{identifier}
            ORDER BY user_id
            LIMIT 2
            """)
    java.util.List<UserDO> selectImportMatches(@Param("identifier") String identifier);

    /**
     * 统计当前启用的系统管理员数量。
     *
     * <p>批量导入封禁最后一组系统管理员前必须复用与单条接口相同的保护，
     * 否则可以通过一次批量操作把平台锁死。口径与单条封禁一致：未软删除且状态为启用。</p>
     *
     * @return 启用中的系统管理员数量
     */
    @Select("""
            SELECT COUNT(*)
            FROM users
            WHERE role_code = 'SYSTEM_ADMIN'
              AND status = 1
              AND deleted_at IS NULL
            """)
    long countEnabledSystemAdmins();

    /**
     * 统计除目标账号外仍具备管理能力的系统管理员数量。
     *
     * <p>供「禁止注销最后一个启用的系统管理员」保护使用。已进入注销冷静期的账号
     * 到期后必然失去管理身份，因此不能算作剩余管理员；已软删除账号同样排除。
     * 调用方必须先在事务内锁定目标账号行再调用本查询，否则两个管理员互相注销时
     * 可能分别看到对方仍在而同时放行，最终无人可管理。</p>
     *
     * @param excludeUserId 需要排除的目标用户 ID（正在发起注销的账号）
     * @return 其余启用、未删除且没有待生效注销申请的系统管理员数量
     */
    @Select("""
            SELECT COUNT(*)
            FROM users
            WHERE role_code = 'SYSTEM_ADMIN'
              AND status = 1
              AND deleted_at IS NULL
              AND deletion_effective_at IS NULL
              AND user_id <> #{excludeUserId}
            """)
    long countOtherEnabledSystemAdmins(@Param("excludeUserId") Long excludeUserId);

    /**
     * 按用户主键批量读取账号摘要。
     *
     * <p>供图片黑名单等管理页面把上传者/操作者 ID 解析成可读姓名。不筛
     * {@code deleted_at}：被封图片可能由已注销账号上传，页面上需要明确显示
     * 「账号已注销」而不是留一个无法解释的 ID。调用方必须先去重并限制条数，
     * 本查询不做分页——它只服务于当前页几十条记录的展示补全。</p>
     *
     * @param ids 用户主键集合，调用方保证非空且数量受限
     * @return 账号摘要行；不存在的 ID 不会出现在结果中
     */
    @Select("""
            <script>
            SELECT user_id, user_uuid, user_no, username, role_code, status, deleted_at
            FROM users
            WHERE user_id IN
            <foreach collection="ids" item="id" open="(" separator="," close=")">#{id}</foreach>
            </script>
            """)
    java.util.List<UserDO> selectBriefsByIds(@Param("ids") java.util.List<Long> ids);
}
