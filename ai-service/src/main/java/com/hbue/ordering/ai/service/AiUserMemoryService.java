package com.hbue.ordering.ai.service;

import com.hbue.ordering.ai.dto.AiUserMemoryCleanupResponse;
import com.hbue.ordering.ai.dto.AiUserMemoryVO;

import java.util.List;
import java.util.Set;

/**
 * L3 跨会话长期偏好语义记忆服务。
 *
 * <p>职责边界：</p>
 * <ul>
 *   <li><b>写入白名单</b>：只接受用户显式表达或确认的偏好，类型固定为
 *       {@code EXPLICIT_PREFERENCE}，来源只允许 {@link #SOURCE_USER_STATEMENT}、
 *       {@link #SOURCE_BUSINESS_CONFIRMED}、{@link #SOURCE_ADMIN}，禁止模型自动推断
 *       （{@code MODEL_INFERRED}）写入；</li>
 *   <li><b>投毒与敏感信息拦截</b>：手机号、证件号、地址、订单号、金额与指令性句式
 *       一律拒绝入库，清洗后正文不超过 120 字；</li>
 *   <li><b>用户隔离</b>：独立集合 {@code ai_user_memory_v1} + 强制 {@code userId} 过滤，
 *       召回命中后还要回查台账确认归属、状态与有效期；</li>
 *   <li><b>可控删除</b>：用户可查看列表、删除单条、清空全部；清空对话历史联动清空记忆；
 *       账号注销清理台账 + 向量 + L2 画像，删除失败保留 DELETING 标记供重试；</li>
 *   <li><b>固定留存</b>：写入后固定 90 天过期（不随召回续期），到期由定时任务物理删除
 *       向量与台账。</li>
 * </ul>
 *
 * <p>召回与定时任务异常都静默降级，不阻断对话主链路；用户主动写入/删除失败返回可重试错误。</p>
 *
 * @author order-system
 * @date 2026-12-25
 */
public interface AiUserMemoryService {

    /** 当前唯一允许的记忆类型：用户显式偏好（L3-C3）。 */
    String MEMORY_TYPE_EXPLICIT_PREFERENCE = "EXPLICIT_PREFERENCE";

    /** 来源：用户主动显式写入。 */
    String SOURCE_USER_STATEMENT = "USER_STATEMENT";

    /** 来源：助手在对话中追问后用户明确确认写入。 */
    String SOURCE_BUSINESS_CONFIRMED = "BUSINESS_CONFIRMED";

    /** 来源：管理员标注（当前未开放写入接口，仅保留白名单枚举值）。 */
    String SOURCE_ADMIN = "ADMIN";

    /** 允许写入的来源白名单；刻意不包含 MODEL_INFERRED，防止模型推测固化为长期记忆。 */
    Set<String> ALLOWED_SOURCES = Set.of(SOURCE_USER_STATEMENT, SOURCE_BUSINESS_CONFIRMED, SOURCE_ADMIN);

    /**
     * 写入一条显式偏好记忆。
     *
     * <p>顺序固定为「台账 PENDING（预生成 docId）→ Milvus 写入 → 台账 ACTIVE」；
     * 同一用户相同正文且未过期时幂等返回已有条目且不续期；功能未开启或不在白名单内
     * 抛出 {@code AI_503_11}；敏感信息或指令性句式抛出 {@code AI_400_05}。</p>
     *
     * @param userId  当前登录用户内部编号（服务端从 JWT 注入）
     * @param content 记忆正文原文
     * @param source  写入来源，必须在 {@link #ALLOWED_SOURCES} 内
     * @return 写入后（或已存在）的记忆条目
     */
    AiUserMemoryVO remember(long userId, String content, String source);

    /**
     * 查询当前用户未过期的有效记忆列表（按创建时间倒序，最多 100 条）。
     *
     * @param userId 当前登录用户内部编号
     * @return 记忆列表；无数据返回空列表
     */
    List<AiUserMemoryVO> list(long userId);

    /**
     * 删除当前用户的一条记忆：先删 Milvus 向量，再删台账行。
     *
     * @param userId 当前登录用户内部编号
     * @param id     记忆主键
     * @throws com.hbue.ordering.common.core.exception.BusinessException 条目不存在或不属于该用户时抛出
     *         {@code AI_404_04}；向量删除失败时抛出 {@code AI_503_05}
     */
    void deleteOne(long userId, long id);

    /**
     * 清空当前用户的全部长期记忆：先删全部向量，再删台账。
     *
     * @param userId 当前登录用户内部编号
     * @return 删除的台账行数
     */
    int clearAll(long userId);

    /**
     * 按当前对话问题召回该用户最相关的长期偏好正文（topK ≤ 3、阈值 ≥ 0.35）。
     *
     * <p>只返回仍为 ACTIVE 且未过期的条目正文；功能未开启、不在白名单、向量库不可用、
     * 台账查询异常等任何失败均静默返回空列表，不阻断对话。</p>
     *
     * @param userId 当前登录用户内部编号
     * @param query  当前用户问题（已过输入防护）
     * @return 召回正文列表，按相似度排序；无命中或降级时返回空列表
     */
    List<String> recall(long userId, String query);

    /**
     * 清理已过期的长期记忆：逐批先删向量再删台账。
     *
     * @return 本次清理删除的台账行数；异常时返回已清理行数并记录日志
     */
    int cleanupExpired();

    /**
     * 重试账号注销遗留的 DELETING 记忆清理（删向量、删 L2 画像、删台账）。
     *
     * @return 本次完成清理的用户数；失败用户保留 DELETING 并记录告警日志
     */
    int retryDeleting();

    /**
     * 账号注销联动清理：标记 DELETING → 删该用户全部记忆向量 → 删 L2 画像 → 删台账。
     *
     * <p>任一步骤失败都会抛出可重试异常，已标记的 DELETING 行保留在台账中，由
     * {@link #retryDeleting()} 与 user-service 扫描重试双重兜底。</p>
     *
     * @param userId 被注销用户内部编号
     * @return 清理结果（删除台账行数与画像清理标记）
     */
    AiUserMemoryCleanupResponse cleanupUser(long userId);
}
