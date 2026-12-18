package com.hbue.ordering.user.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.user.model.NicknameBlacklistDO;

import java.util.List;

/**
 * 昵称黑名单契约：匹配判定、处置自动收录与管理端词条维护。
 *
 * <p>匹配口径为「规范化 + 包含匹配」：词库与输入共用同一套规范化规则，任一生效词条
 * 是输入规范化结果的子串即命中。精确匹配挡不住加标点的「原名！」、前后加词的
 * 「官方代刷」与全角空格混写，包含匹配把三者一并拦下；代价是短词条误伤面大，
 * 因此自动收录要求规范化后至少 2 字，1 字词条只允许人工录入。</p>
 *
 * <p>词条是单表聚合，接口继承 {@link IService} 复用 MyBatis-Plus 的基础单表能力。
 * 规范化、查重与来源标记仍由本接口的领域方法保证，调用方不要用通用 {@code save}
 * 直接写入词条，否则会绕过规范化与唯一键冲突的业务提示。</p>
 *
 * @author order-system
 * @date 2026-12-03
 */
public interface NicknameBlacklistService extends IService<NicknameBlacklistDO> {

    /**
     * 判断昵称是否命中任一生效词条。
     *
     * <p>本人改昵称与注册共用此入口。命中时调用方统一返回 409，且不回显命中的词，
     * 避免用户通过错误提示探测词库内容。</p>
     *
     * @param cleanedNickname 已经过清洗的昵称
     * @return true 表示命中黑名单
     */
    boolean matchesBlocked(String cleanedNickname);

    /**
     * 违规昵称处置时自动收录原昵称，与处置主流程共用同一事务。
     *
     * <p>收录后用户改不回原名，也改不成任何包含原名的字符串。已存在时幂等跳过，
     * 不覆盖原有来源；规范化后不足 2 字不收录，避免短词误伤正常昵称。</p>
     *
     * @param originalTerm 处置前的原昵称
     * @param operatorId   执行处置的管理员编号，可为空
     * @return 调用后原名是否已在黑名单中（新收录或早已存在都返回 true）
     */
    boolean collectAfterReset(String originalTerm, Long operatorId);

    /**
     * 查询词条列表，供管理端黑名单页使用。
     *
     * @param keyword 关键词，按原文或匹配键模糊过滤；空表示不过滤
     * @param enabled 启停过滤；null 表示不过滤
     * @return 词条列表，按录入时间倒序
     */
    List<NicknameBlacklistDO> list(String keyword, Boolean enabled);

    /**
     * 人工录入词条。
     *
     * <p>服务端按统一口径生成匹配键，因此「代刷」「代 刷」「ＤＡＩＳＨＵＡ」录入后
     * 同键，唯一键挡住重复；人工录入允许 1 字词条，由管理员自行评估误伤面。</p>
     *
     * @param term       词条原文
     * @param note       备注
     * @param operatorId 录入管理员编号，可为空
     * @return 新录入的词条
     * @throws BusinessException 词条为空、超长或已存在（含空格/全角变体）时抛出
     */
    NicknameBlacklistDO add(String term, String note, Long operatorId);

    /**
     * 启停词条。停用后该词立即不再命中，已被处置的历史昵称不受影响。
     *
     * @param id      词条编号
     * @param enabled 目标状态
     * @throws BusinessException 词条不存在时抛出
     */
    void setEnabled(Long id, boolean enabled);

    /**
     * 物理删除词条。
     *
     * @param id 词条编号
     * @throws BusinessException 词条不存在时抛出
     */
    void delete(Long id);
}
