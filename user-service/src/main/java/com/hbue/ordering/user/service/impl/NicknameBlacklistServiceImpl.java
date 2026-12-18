package com.hbue.ordering.user.service.impl;

import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.core.nickname.NicknameRules;
import com.hbue.ordering.user.mapper.NicknameBlacklistMapper;
import com.hbue.ordering.user.model.NicknameBlacklistDO;
import com.hbue.ordering.user.service.NicknameBlacklistService;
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
 * <p>继承 {@link ServiceImpl} 复用 MyBatis-Plus 的单表基础能力；现有 Mapper 字段与
 * 构造器保留，领域方法继续显式依赖它，不依赖父类 {@code baseMapper} 的注入时机。</p>
 *
 * @author order-system
 * @date 2026-12-03
 */
@Service
public class NicknameBlacklistServiceImpl
        extends ServiceImpl<NicknameBlacklistMapper, NicknameBlacklistDO>
        implements NicknameBlacklistService {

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

    /**
     * 昵称黑名单数据访问。
     */
    private final NicknameBlacklistMapper blacklistMapper;

    /**
     * 创建昵称黑名单服务。
     *
     * @param blacklistMapper 黑名单词条数据访问
     */
    public NicknameBlacklistServiceImpl(NicknameBlacklistMapper blacklistMapper) {
        this.blacklistMapper = blacklistMapper;
    }

    /**
     * {@inheritDoc}
     */
    @Override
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
     * {@inheritDoc}
     *
     * <p>传播级别 REQUIRED：与处置主流程共用同一事务——收录失败整体回滚，
     * 避免「名字改了但原名没进黑名单、用户立刻改回去」的窗口。</p>
     */
    @Override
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
     * {@inheritDoc}
     */
    @Override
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
     * {@inheritDoc}
     */
    @Override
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
     * {@inheritDoc}
     */
    @Override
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
     * {@inheritDoc}
     */
    @Override
    @Transactional
    public void delete(Long id) {
        if (blacklistMapper.deleteById(id) != 1) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND, "词条不存在");
        }
    }
}
