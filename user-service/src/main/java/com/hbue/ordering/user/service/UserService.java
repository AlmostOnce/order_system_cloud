package com.hbue.ordering.user.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.hbue.ordering.user.api.dto.UserPasswordVerifyCommand;
import com.hbue.ordering.user.api.dto.UserRegisterCommand;
import com.hbue.ordering.user.api.vo.UserBasicVO;
import com.hbue.ordering.user.dto.request.ChangeOwnEmailRequest;
import com.hbue.ordering.user.dto.request.UpdateProfileRequest;
import com.hbue.ordering.user.model.UserDO;
import com.hbue.ordering.user.vo.UserProfileVO;

import java.time.LocalDateTime;

/**
 * 用户业务服务契约。
 *
 * <p>负责维护 user-service 所属的用户账户数据，包括注册、账号认证、角色和
 * 账号状态管理及启动期引导。密码哈希只在本服务持久化；跨服务调用通过 API
 * 契约传输必要的用户信息，不允许其他服务直接访问 users 表。</p>
 *
 * @author order-system
 * @date 2026-09-20
 */
public interface UserService extends IService<UserDO> {
    java.util.Map<Long, String> getAvatarUrls(java.util.List<Long> userIds);

    UserProfileVO updateOwnProfile(Long userId, UpdateProfileRequest request);

    /**
     * 独立验证登录密码和邮箱验证码后，只更新本人邮箱。
     */
    void changeOwnEmail(Long userId, ChangeOwnEmailRequest request);

    /**
     * 更新当前用户头像，不接收调用方指定的其他账号。
     */
    Long resolvePublicUserId(String userUuid);

    void updateOwnAvatar(Long userId, String fileKey);

    /**
     * 根据用户 ID 查询用户基础信息。
     *
     * @param userId 用户 ID
     * @return 用户基础信息
     * @throws com.hbue.ordering.common.core.exception.BusinessException 用户不存在、已停用或已删除时抛出
     */
    UserBasicVO getUserById(Long userId);

    /**
     * 注册用户。
     *
     * @param command 用户注册命令
     * @return 注册成功的用户基础信息
     * @throws com.hbue.ordering.common.core.exception.BusinessException 用户名或邮箱冲突时抛出
     */
    UserBasicVO register(UserRegisterCommand command);

    /**
     * 校验用户账号密码。
     *
     * @param command 用户密码校验命令
     * @return 校验成功的用户基础信息
     * @throws com.hbue.ordering.common.core.exception.BusinessException 用户不存在、状态不可用或密码不匹配时统一抛出认证失败
     */
    UserBasicVO authenticate(UserPasswordVerifyCommand command);

    /**
     * 安全引导系统管理员账号。
     *
     * <p>已存在启用且未删除的 {@code SYSTEM_ADMIN} 时跳过且不做任何修改，
     * 避免环境变量覆盖已有账号；用户名或邮箱被其他账号占用时拒绝引导。</p>
     *
     * @param username    管理员用户名
     * @param email       管理员邮箱
     * @param rawPassword 管理员明文密码
     * @return 是否实际创建了新账号
     * @throws com.hbue.ordering.common.core.exception.BusinessException 用户名或邮箱被其他账号占用时抛出
     */
    boolean bootstrapSystemAdmin(
            String username,
            String email,
            String rawPassword
    );

    /**
     * 安全引导初始总经理账号，并写入其全平台数据范围。
     *
     * <p>总经理是数据范围授予链的根（见角色权限设计 §3.5），必须带外产生。
     * 账号与其 {@code PLATFORM} 范围在同一本地事务内提交，避免出现
     * "有总经理但没有范围"的半个状态。</p>
     *
     * @param username    总经理用户名
     * @param email       总经理邮箱
     * @param rawPassword 总经理明文密码
     * @return 是否实际创建了新账号
     * @throws com.hbue.ordering.common.core.exception.BusinessException 账号冲突或全平台范围写入失败时抛出，事务内账号创建随之回滚
     */
    boolean bootstrapGeneralManager(
            String username,
            String email,
            String rawPassword
    );

    /**
     * 修改指定用户的角色编码。
     *
     * <p>角色分配是技术角色的职责，只写 {@code users.role_code}，不涉及数据范围。
     * 受硬约束①保护：禁止修改本人角色编码（自我提权），对外表现为 403；
     * 目标角色必须是 {@link com.hbue.ordering.common.core.role.RoleCode}
     * 中已定义的编码，否则返回 400；目标用户不存在返回 404。</p>
     *
     * @param operatorId   操作者用户 ID
     * @param targetUserId 目标用户 ID
     * @param roleCode     目标角色编码
     * @return 变更后的用户基础信息
     * @throws com.hbue.ordering.common.core.exception.BusinessException 操作者无效、修改本人角色、目标用户不存在或角色编码无效时抛出
     */
    UserBasicVO assignRole(
            Long operatorId,
            Long targetUserId,
            String roleCode
    );

    /**
     * 封禁或解封指定账号（违规处置方案 §2）。
     *
     * <p>账号生命周期是技术角色的职责（角色权限设计 §3.3），只改
     * {@code users.status} 与 {@code users.banned_until}，不触碰业务数据。
     * 受硬约束③保护：禁止封禁**最后一个处于启用状态的** {@code SYSTEM_ADMIN}
     * （对外表现为 409），避免系统进入"无人可管理"的死局。目标用户不存在返回 404，
     * 目标状态不是 0/1 返回 400。</p>
     *
     * <p>量刑语义：封禁时可携带 {@code bannedUntil} 作为截止时间（NULL 表示永久封禁），
     * 解封时必须缺省；给出的截止时间必须晚于服务器当前时间。封禁即时生效——身份内部
     * 查询按 {@code status=1} 过滤，被封账号的存量令牌在下一次请求即 401、登录被拦；
     * 到期不靠定时扫描，由登录/令牌刷新路径惰性判断自动解封（见 {@code releaseExpiredBan}）。</p>
     *
     * @param operatorId   操作者用户 ID
     * @param targetUserId 目标用户 ID
     * @param status       目标状态：1 启用（解封），0 封禁
     * @param bannedUntil  封禁截止时间：仅封禁时有意义，缺省表示永久封禁；解封时必须为 null
     * @throws com.hbue.ordering.common.core.exception.BusinessException 目标状态无效、解封携带截止时间、截止时间在过去、目标用户不存在或封禁最后一个启用的系统管理员时抛出
     */
    void updateUserStatus(
            Long operatorId,
            Long targetUserId,
            Integer status,
            LocalDateTime bannedUntil
    );

    /**
     * 强制指定账号的全部会话下线。
     *
     * <p>只递增 {@code credential_version}，不改账号状态与角色。各资源服务每次请求都会
     * 比对 JWT 里的凭据版本，认证服务刷新时也比对 Refresh Token 里的版本，因此目标账号
     * 手上的两类令牌会一起失效，必须重新登录。与"停用"的区别是账号本身仍然可用——
     * 处置"令牌疑似泄露""公共设备忘记退出"这类问题时只该用这个轻手段。</p>
     *
     * @param operatorId   操作者用户 ID
     * @param targetUserId 目标用户 ID
     * @throws com.hbue.ordering.common.core.exception.BusinessException 操作者无效或目标用户不存在时抛出
     */
    void revokeUserSessions(
            Long operatorId,
            Long targetUserId
    );

    /**
     * 一键重置指定账号的违规头像，并按处罚升级制自动量刑（台账 B4 + 违规处置方案 §3）。
     *
     * <p>处置动作含四步：把头像的内容对象键写入文件服务黑名单（同一张图换任何文件键、
     * 传到任何业务位都进不来）→ 逻辑删除原文件并按引用情况回收物理文件（直链立即 404）
     * → 清空 {@code avatar_file_key}（评论/评价读实时头像，全端展示立即回落默认头像）
     * → 审计 {@code USER_AVATAR_RESET} 记录原文件键。目标未设置自定义头像返回 409。</p>
     *
     * <p>处置成功后进入升级制量刑：查该用户 AVATAR 类型最近 30 天的前科，首违发警告
     * 通知（尽力而为，失败不阻断），30 天内再犯自动封禁 7 天（目标已封禁或最后一个
     * 启用的系统管理员时降级为警告）；每次处置都记一条 {@code user_violation} 前科，
     * 只有「封禁头像」计数，管理员手动封禁不进前科。</p>
     *
     * <p>已知可接受的瑕疵：图片组是 {@code public, max-age=3600} 缓存，重置后部分浏览器
     * 最长 1 小时内仍显示旧头像，缓存到期后自动消失；这不是缺陷，是分级缓存的既定代价。</p>
     *
     * @param operatorId   操作者（管理员）用户 ID
     * @param targetUserId 目标用户 ID
     * @throws com.hbue.ordering.common.core.exception.BusinessException 目标不存在、未设置自定义头像或文件服务不可用时抛出
     */
    void resetUserAvatar(
            Long operatorId,
            Long targetUserId
    );

    /**
     * 一键重置指定账号的违规昵称，并按处罚升级制自动量刑（台账 B5 + 违规昵称处置方案 §5）。
     *
     * <p>处置形态是「换成固定名」不是「改回原名加后缀」：新昵称一律由系统生成 =
     * 固定前缀「违规昵称」+ {@code #} + 16 位随机 hex（如「违规昵称#a3f9c2e17b4d8065」），
     * 不保留原昵称——原名是引流或辱骂文本，继续外显等于没有处置。管理员不能指定，
     * 保证口径统一且不可伪造。改名同时把原昵称收进昵称黑名单（规范化 + 包含匹配），
     * 用户改不回原名也改不成任何包含原名的字符串。</p>
     *
     * <p>改名必须配一次令牌作废：昵称随 JWT 的 {@code username} 声明下发，评论/评价
     * 发布时从令牌取值落快照，不作废旧令牌则最长 30 分钟内仍能以旧昵称发言。因此本
     * 处置会递增 {@code credential_version} 并写 {@code sessions_revoked_at}，目标账号
     * 所有端下一次请求即 401、需重新登录。</p>
     *
     * <p>量刑与头像方案共用前科表但按类型分开计数（NICKNAME 独立账本）：首违警告
     * 通知，30 天内再犯自动封 7 天；目标已封禁或为最后一个启用的系统管理员时降级
     * 为警告。处置成功但通知失败时管理员会重试，最近一条 NICKNAME 前科的 detail
     * 以 {@code "=>" + 当前昵称} 结尾即判定为重复提交，直接返回上次结果。</p>
     *
     * @param operatorId   操作者（管理员）用户 ID
     * @param targetUserId 目标用户 ID
     * @return 处置结果：新昵称、原名是否已进黑名单、实际处罚
     * @throws com.hbue.ordering.common.core.exception.BusinessException 对本人执行、目标不存在、
     *         新昵称生成冲突或并发处置冲突时抛出
     */
    com.hbue.ordering.user.vo.NicknameResetVO resetNickname(
            Long operatorId,
            Long targetUserId
    );

    /**
     * 管理端开通邀请账号（仅运营角色，不含学生）。
     *
     * <p>账号创建后处于「启用但邮箱未验证」状态：管理员不设定密码，系统写入
     * 一个无明文的随机哈希；被邀请人打开管理员转交的开通链接后自行设置密码，激活成功
     * 同时标记邮箱已验证。这样既补上管理端开通入口，又不让管理员掌握他人凭据。</p>
     *
     * <p>用户名沿用本人改昵称的清洗与长度口径，并受处置标记与黑名单约束；
     * 邮箱按小写规范化后查重。账号创建写审计 {@code ACCOUNT_CREATE}。</p>
     *
     * @param operatorId 操作者（系统管理员）用户 ID
     * @param request    用户名、邮箱与目标角色
     * @return 开通结果：对外标识、用户号、用户名、角色与邮箱；<b>inviteLink 尚为 null</b>，
     *         由控制器在账号落库后签发并回填，链接生成失败也保留账号
     * @throws com.hbue.ordering.common.core.exception.BusinessException 角色不合法、学生角色、
     *         用户名或邮箱冲突时抛出
     */
    com.hbue.ordering.user.vo.AdminAccountCreateResultVO createInvitedAccount(
            Long operatorId,
            com.hbue.ordering.user.dto.request.CreateAdminAccountRequest request
    );
}
