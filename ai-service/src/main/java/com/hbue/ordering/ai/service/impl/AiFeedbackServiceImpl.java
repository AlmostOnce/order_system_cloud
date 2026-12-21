package com.hbue.ordering.ai.service.impl;

import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.hbue.ordering.ai.dto.AiFeedbackSubmitRequest;
import com.hbue.ordering.ai.dto.AiFeedbackSummaryResponse;
import com.hbue.ordering.ai.dto.AiFeedbackVO;
import com.hbue.ordering.ai.mapper.AiFeedbackMapper;
import com.hbue.ordering.ai.mapper.AiInvocationLogMapper;
import com.hbue.ordering.ai.model.AiFeedbackDO;
import com.hbue.ordering.ai.model.AiInvocationLogDO;
import com.hbue.ordering.ai.service.AiFeedbackService;
import com.hbue.ordering.ai.support.AiErrorCode;
import com.hbue.ordering.ai.support.AiScene;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.List;

/**
 * AI 回答反馈服务实现。
 *
 * <p><strong>归属与状态校验</strong>：用户只能对自己发起且状态为 {@code SUCCESS} 的调用
 * 提交反馈。调用记录不存在返回 404，归属他人返回 403，失败调用返回 400——三类原因
 * 分开便于前端区分是「记录已过期」「越权」还是「本次未生成有效回答」。</p>
 *
 * <p><strong>幂等策略</strong>：数据库唯一键 {@code (invocation_id, user_id)} 兜住并发
 * 重复提交。常规路径先查后插/更；极端并发撞唯一键时捕获 {@link DuplicateKeyException}
 * 后回查并更新最新评价与原因，保证用户改选「赞 → 踩」永远幂等且不报 500。</p>
 *
 * <p><strong>隐私边界</strong>：日志只记录 feedbackId、invocationId、rating 与场景，
 * 不输出原因正文与对话内容。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
@Service
public class AiFeedbackServiceImpl
        extends ServiceImpl<AiFeedbackMapper, AiFeedbackDO>
        implements AiFeedbackService {

    /**
     * 日志对象。
     */
    private static final Logger log = LoggerFactory.getLogger(AiFeedbackServiceImpl.class);

    /**
     * 正向反馈取值。
     */
    private static final int RATING_POSITIVE = 1;

    /**
     * 负向反馈取值。
     */
    private static final int RATING_NEGATIVE = -1;

    /**
     * 只有成功生成回答的模型调用才允许评价。
     */
    private static final String INVOCATION_STATUS_SUCCESS = "SUCCESS";

    /**
     * 反馈原因最大长度（按 Unicode 码点计数），与表字段 {@code VARCHAR(500)} 对齐。
     */
    private static final int MAX_REASON_CODE_POINTS = 500;

    /**
     * 汇总默认天数与允许范围。
     */
    private static final int DEFAULT_SUMMARY_DAYS = 7;
    private static final int MIN_SUMMARY_DAYS = 1;
    private static final int MAX_SUMMARY_DAYS = 90;

    /**
     * 负面原因 Top N 上限。
     */
    private static final int TOP_REASON_LIMIT = 10;

    /**
     * 反馈数据访问。
     */
    private final AiFeedbackMapper feedbackMapper;

    /**
     * 模型调用审计数据访问，用于归属与状态校验。
     */
    private final AiInvocationLogMapper invocationLogMapper;

    /**
     * 创建反馈服务实现。
     *
     * @param feedbackMapper      反馈数据访问
     * @param invocationLogMapper 模型调用审计数据访问
     */
    public AiFeedbackServiceImpl(AiFeedbackMapper feedbackMapper,
                                 AiInvocationLogMapper invocationLogMapper) {
        this.feedbackMapper = feedbackMapper;
        this.invocationLogMapper = invocationLogMapper;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public AiFeedbackVO submit(long userId, AiFeedbackSubmitRequest request) {
        if (request == null || request.getInvocationId() == null || request.getInvocationId() <= 0) {
            throw new BusinessException(AiErrorCode.INVALID_INPUT, "调用记录编号不能为空且必须为正数");
        }
        int rating = validateRating(request.getRating());
        String reason = normalizeReason(request.getReason());
        long invocationId = request.getInvocationId();

        // 1. 校验调用记录存在、归属当前用户且执行成功。
        AiInvocationLogDO invocation = invocationLogMapper.selectByIdForFeedback(invocationId);
        if (invocation == null) {
            throw new BusinessException(AiErrorCode.FEEDBACK_INVOCATION_NOT_FOUND);
        }
        if (invocation.getUserId() == null || invocation.getUserId() != userId) {
            // 不允许替他人提交反馈，也不允许探测他人 invocationId 的状态。
            throw new BusinessException(CommonErrorCode.FORBIDDEN, "无权对该调用记录提交反馈");
        }
        if (!INVOCATION_STATUS_SUCCESS.equals(invocation.getStatus())) {
            throw new BusinessException(AiErrorCode.FEEDBACK_NOT_ALLOWED);
        }

        // 2. 幂等保存：已有记录则更新，无记录则插入，并发撞唯一键则回查再更新。
        AiFeedbackDO existing = feedbackMapper.selectByInvocationAndUser(invocationId, userId);
        if (existing != null) {
            feedbackMapper.updateFeedback(existing.getId(), rating, reason);
            existing.setRating(rating);
            existing.setReason(reason);
            log.info("AI 反馈已幂等更新，feedbackId={}, invocationId={}, rating={}",
                    existing.getId(), invocationId, rating);
            return toVO(existing);
        }

        AiFeedbackDO row = new AiFeedbackDO();
        row.setInvocationId(invocationId);
        row.setUserId(userId);
        row.setRating(rating);
        row.setReason(reason);
        try {
            feedbackMapper.insertFeedback(row);
            log.info("AI 反馈已提交，feedbackId={}, invocationId={}, scene={}, rating={}",
                    row.getId(), invocationId, invocation.getSceneCode(), rating);
            return toVO(row);
        } catch (DuplicateKeyException duplicate) {
            // 并发重复提交撞上唯一键 (invocation_id, user_id)：回查并更新为最新选择。
            AiFeedbackDO concurrent = feedbackMapper.selectByInvocationAndUser(invocationId, userId);
            if (concurrent == null) {
                throw duplicate;
            }
            feedbackMapper.updateFeedback(concurrent.getId(), rating, reason);
            concurrent.setRating(rating);
            concurrent.setReason(reason);
            log.info("AI 反馈并发重复提交已收敛为更新，feedbackId={}, invocationId={}, rating={}",
                    concurrent.getId(), invocationId, rating);
            return toVO(concurrent);
        }
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public AiFeedbackSummaryResponse summarize(Integer days, String sceneCode) {
        int windowDays = days == null ? DEFAULT_SUMMARY_DAYS : days;
        if (windowDays < MIN_SUMMARY_DAYS || windowDays > MAX_SUMMARY_DAYS) {
            throw new BusinessException(AiErrorCode.INVALID_INPUT,
                    "统计天数必须在 " + MIN_SUMMARY_DAYS + "~" + MAX_SUMMARY_DAYS + " 之间");
        }
        String normalizedScene = null;
        if (sceneCode != null && !sceneCode.isBlank()) {
            normalizedScene = AiScene.fromCode(sceneCode)
                    .orElseThrow(() -> new BusinessException(AiErrorCode.INVALID_INPUT, "未知的 AI 场景编码"))
                    .getCode();
        }
        LocalDateTime toTime = LocalDateTime.now();
        LocalDateTime fromTime = toTime.minusDays(windowDays);

        List<AiFeedbackMapper.SummaryRow> rows = feedbackMapper.selectSummary(fromTime, toTime, normalizedScene);
        long total = 0L;
        long positive = 0L;
        long negative = 0L;
        List<AiFeedbackSummaryResponse.Item> items = new java.util.ArrayList<>(rows.size());
        for (AiFeedbackMapper.SummaryRow row : rows) {
            total += row.totalCount();
            positive += row.positiveCount();
            negative += row.negativeCount();
            items.add(new AiFeedbackSummaryResponse.Item(
                    row.sceneCode(), row.provider(), row.model(),
                    row.totalCount(), row.positiveCount(), row.negativeCount(),
                    rate(row.negativeCount(), row.totalCount())));
        }
        List<AiFeedbackSummaryResponse.ReasonItem> reasons = feedbackMapper
                .selectTopNegativeReasons(fromTime, toTime, normalizedScene, TOP_REASON_LIMIT)
                .stream()
                .map(row -> new AiFeedbackSummaryResponse.ReasonItem(row.reason(), row.count()))
                .toList();

        return new AiFeedbackSummaryResponse(
                windowDays, fromTime, toTime, normalizedScene,
                total, positive, negative, rate(negative, total),
                items, reasons);
    }

    /**
     * 校验评价取值仅允许 1（赞）或 -1（踩）。
     *
     * @param rating 原始评价
     * @return 校验后的评价
     */
    private int validateRating(Integer rating) {
        if (rating == null || (rating != RATING_POSITIVE && rating != RATING_NEGATIVE)) {
            throw new BusinessException(AiErrorCode.INVALID_INPUT, "评价只允许 1（赞）或 -1（踩）");
        }
        return rating;
    }

    /**
     * 规整可选原因文本，按 Unicode 码点校验长度，空串转为 null。
     *
     * @param raw 原始原因
     * @return 规整后的原因
     */
    private String normalizeReason(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.strip();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.codePointCount(0, trimmed.length()) > MAX_REASON_CODE_POINTS) {
            throw new BusinessException(AiErrorCode.INPUT_TOO_LONG,
                    "反馈原因不能超过 " + MAX_REASON_CODE_POINTS + " 个字符");
        }
        return trimmed;
    }

    /**
     * 计算负面率并保留四位小数；分母为 0 时返回 0.0。
     *
     * @param negative 踩数
     * @param total    总数
     * @return 负面率（0~1）
     */
    private double rate(long negative, long total) {
        if (total <= 0L || negative <= 0L) {
            return 0.0;
        }
        return BigDecimal.valueOf(negative)
                .divide(BigDecimal.valueOf(total), 4, RoundingMode.HALF_UP)
                .doubleValue();
    }

    /**
     * 反馈行转视图。
     *
     * @param row 反馈记录
     * @return 反馈视图
     */
    private AiFeedbackVO toVO(AiFeedbackDO row) {
        return new AiFeedbackVO(
                row.getId(), row.getInvocationId(), row.getRating(),
                row.getReason(), row.getCreatedAt());
    }
}
