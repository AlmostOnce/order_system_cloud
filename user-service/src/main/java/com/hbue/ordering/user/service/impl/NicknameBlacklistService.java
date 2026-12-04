package com.hbue.ordering.user.service.impl;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.core.nickname.NicknameRules;
import com.hbue.ordering.user.mapper.NicknameBlacklistMapper;
import com.hbue.ordering.user.model.NicknameBlacklistDO;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 昵称黑名单：匹配判定、处置自动收录与管理端词条维护（违规昵称处置方案 §3.3/§5.3）。
 *
 * <p>匹配口径为「规范化 + 包含匹配」：词库与输入共用 {@link NicknameRules#normalize}，
 * 任一生效词条是输入规范化结果的子串即命中。精确匹配挡不住加标点的「原名！」、
 * 前后加词的「官方代刷」与全角空格混写——包含匹配把三者一并拦下；
 * 代价是短词条误伤面大，因此自动收录要求规范化后至少 2 字，1 字词条只允许人工录入。
 * 系统生成的处置名（固定「违规昵称#16位标记」）不含原昵称，由
 * {@link NicknameRules#looksLikeTaggedName} 单独禁止用户自助设置。</p>
 *
 * <p>词条量级预计几十到几百条，每次改昵称全量读 {@code enabled=1} 后暴力
 * contains，微秒级完成。刻意不做缓存：词库启停立即生效，不存在「停用了
 * 还能命中」的窗口。</p>
 *
 * @author order-system
 * @date 2026-12-03
 */
@Service
public class NicknameBlacklistService {

    /**
     * 词条来源：处置自动收录。
     */
    public static final String SOURCE_RESET = "RESET";

    /**
     * 词条来源：人工录入。
     */
    public static final String SOURCE_MANUAL = "MANUAL";

    /**
     * 自动收录的最小规范化长度（码点）。1 字词条如「傻」会命中「傻瓜相机」，
     * 自动收录场景必须排除；人工录入允许 1 字，由列表标黄人工盯。
     */
    private static final int AUTO_COLLECT_MIN_CODEPOINTS = 2;

    /**
     * 词条长度上限（码点），与列宽 VARCHAR(64) 一致。
     */
    private static final int TERM_MAX_CODEPOINTS = 64;

    private final NicknameBlacklistMapper blacklistMapper;

    /**
     * 创建昵称黑名单服务。
     *
     * @param blacklistMapper 黑名单词条数据访问
     */
    public NicknameBlacklistService(NicknameBlacklistMapper blacklistMapper) {
        this.blacklistMapper = blacklistMapper;
    }

    /**
     * 判断昵称是否命中任一生效词条（本人改昵称与注册的统一入口）。
     *
     * @param cleanedNickname 已经过 {@link NicknameRules#clean} 的昵称
     * @return true 表示命中黑名单，调用方统一返回 409 且不回显命中词
     */
    public boolean matchesBlocked(String cleanedNickname) {
        String normalizedInput = NicknameRules.normalize(cleanedNickname);
        if (normalizedInput.isEmpty()) {
            return false;
        }
        for (NicknameBlacklistDO entry : blacklistMapper.selectAllEnabled()) {
            // 词条在录入时已规范化；包含匹配是本方案的核心口径（§3.3）。
            if (entry.getNormalized() != null
                    && !entry.getNormalized().isEmpty()
                    && normalizedInput.contains(entry.getNormalized())) {
                return true;
            }
        }
        return false;
    }

    /**
     * 处置时自动收录原昵称（同事务调用，方案 §5.2 第 7 步）。
     *
     * <p>这是让黑名单真正生效的关键一步：收录后用户改不回原名，也改不成任何
     * 包含原名的字符串，只能换个干净的名字。处置名本身不含原昵称，不在包含匹配
     * 范围内，另由 {@link NicknameRules#looksLikeTaggedName} 禁止用户自助设置。
     * 已存在（重复处置同一人、或词条曾以其它来源录入）时幂等跳过，不覆盖原有来源。</p>
     *
     * <p>传播级别 REQUIRED：与处置主流程共用同一事务——收录失败整体回滚，
     * 避免「名字改了但原名没进黑名单、用户立刻改回去」的窗口。</p>
     *
     * @param originalTerm 原昵称（处置前的值）
     * @param operatorId   执行处置的管理员
     * @return 调用后原名是否已在黑名单中（新收录或早已存在都返回 true）
     */
    @Transactional(propagation = Propagation.REQUIRED)
    public boolean collectAfterReset(String originalTerm, Long operatorId) {
        String normalized = NicknameRules.normalize(originalTerm);
        // 规范化后不足 2 字不自动收录：1 字词条误伤面大（「傻」命中「傻瓜相机」），
        // 这类词交给管理员人工评估后在黑名单页录入。
        if (normalized.codePointCount(0, normalized.length()) < AUTO_COLLECT_MIN_CODEPOINTS) {
            return false;
        }
        if (blacklistMapper.selectByNormalized(normalized) != null) {
            return true;
        }
        NicknameBlacklistDO entry = new NicknameBlacklistDO();
        entry.setTerm(originalTerm);
        entry.setNormalized(normalized);
        entry.setSource(SOURCE_RESET);
        entry.setEnabled(1);
        entry.setNote("");
        entry.setOperatorId(operatorId == null ? 0L : operatorId);
        LocalDateTime now = LocalDateTime.now();
        entry.setCreatedAt(now);
        entry.setUpdatedAt(now);
        try {
            blacklistMapper.insert(entry);
        } catch (org.springframework.dao.DuplicateKeyException exception) {
            // 并发处置同一昵称时唯一键兜底：词条已在，按幂等成功处理。
        }
        return true;
    }

    /**
     * 词条列表（管理端黑名单页）。
     *
     * @param keyword 关键词，按原文或匹配键模糊过滤；空表示不过滤
     * @param enabled 启停过滤；null 表示不过滤
     * @return 词条列表，按录入时间倒序
     */
    public List<NicknameBlacklistDO> list(String keyword, Boolean enabled) {
        var wrapper = new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<NicknameBlacklistDO>();
        if (keyword != null && !keyword.isBlank()) {
            String like = keyword.trim();
            // LIKE 值经 Wrapper 参数绑定，不拼接 SQL；反斜杠与通配符转义交给
            // MySQL 默认转义即可，业务值不参与语句结构。
            wrapper.and(w -> w.like("term", like).or().like("normalized", like));
        }
        if (enabled != null) {
            wrapper.eq("enabled", enabled ? 1 : 0);
        }
        wrapper.orderByDesc("created_at");
        return blacklistMapper.selectList(wrapper);
    }

    /**
     * 人工录入词条（管理端黑名单页）。
     *
     * <p>服务端按同一 normalize 口径生成匹配键，因此「代刷」与「代 刷」「ＤＡＩＳＨＵＡ」
     * 录入结果同键，唯一键挡住重复。允许 1 字词条（人工评估过的短词），
     * 与自动收录的 2 字下限不同。</p>
     *
     * @param term       词条原文
     * @param note       备注
     * @param operatorId 录入管理员
     * @return 新录入的词条
     * @throws BusinessException 词条为空、超长或已存在（含空格/全角变体）时抛出
     */
    @Transactional
    public NicknameBlacklistDO add(String term, String note, Long operatorId) {
        String trimmed = term == null ? "" : term.trim();
        if (trimmed.isEmpty()) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "词条不能为空");
        }
        if (trimmed.codePointCount(0, trimmed.length()) > TERM_MAX_CODEPOINTS) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "词条长度不能超过 64 个字符");
        }
        String normalized = NicknameRules.normalize(trimmed);
        if (normalized.isEmpty()) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "词条不能只包含空白字符");
        }
        if (blacklistMapper.selectByNormalized(normalized) != null) {
            throw new BusinessException(CommonErrorCode.CONFLICT, "词条已存在（含空格或全角变体）");
        }
        NicknameBlacklistDO entry = new NicknameBlacklistDO();
        entry.setTerm(trimmed);
        entry.setNormalized(normalized);
        entry.setSource(SOURCE_MANUAL);
        entry.setEnabled(1);
        entry.setNote(note == null ? "" : note.trim());
        entry.setOperatorId(operatorId == null ? 0L : operatorId);
        LocalDateTime now = LocalDateTime.now();
        entry.setCreatedAt(now);
        entry.setUpdatedAt(now);
        try {
            blacklistMapper.insert(entry);
        } catch (org.springframework.dao.DuplicateKeyException exception) {
            // 并发录入同一词条：唯一键兜底，转可理解的冲突提示。
            throw new BusinessException(CommonErrorCode.CONFLICT, "词条已存在（含空格或全角变体）");
        }
        return entry;
    }

    /**
     * 启停词条（误收录时停用，该词立即可用；已有昵称不受影响）。
     *
     * @param id      词条 ID
     * @param enabled 目标状态
     * @throws BusinessException 词条不存在时抛出
     */
    @Transactional
    public void setEnabled(Long id, boolean enabled) {
        NicknameBlacklistDO entry = blacklistMapper.selectById(id);
        if (entry == null) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND, "词条不存在");
        }
        NicknameBlacklistDO update = new NicknameBlacklistDO();
        update.setId(id);
        update.setEnabled(enabled ? 1 : 0);
        blacklistMapper.updateById(update);
    }

    /**
     * 物理删除词条。
     *
     * @param id 词条 ID
     * @throws BusinessException 词条不存在时抛出
     */
    @Transactional
    public void delete(Long id) {
        if (blacklistMapper.deleteById(id) != 1) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND, "词条不存在");
        }
    }
}
