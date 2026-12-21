package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.dto.AiFeedbackSubmitRequest;
import com.hbue.ordering.ai.dto.AiFeedbackSummaryResponse;
import com.hbue.ordering.ai.dto.AiFeedbackVO;
import com.hbue.ordering.ai.mapper.AiFeedbackMapper;
import com.hbue.ordering.ai.mapper.AiInvocationLogMapper;
import com.hbue.ordering.ai.model.AiFeedbackDO;
import com.hbue.ordering.ai.model.AiInvocationLogDO;
import com.hbue.ordering.ai.support.AiErrorCode;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * AI 反馈服务单元测试。
 *
 * <p>覆盖 P2-2 的全部边界：首次提交、重复提交幂等更新、并发撞唯一键收敛为更新、
 * 调用记录不存在、跨用户越权拒绝、失败调用拒绝、非法评价取值、时间窗与负面率聚合。
 * 测试全部使用桩对象，不连接数据库。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
class AiFeedbackServiceImplTest {

    /**
     * 反馈 Mapper 桩。
     */
    private AiFeedbackMapper feedbackMapper;

    /**
     * 调用审计 Mapper 桩。
     */
    private AiInvocationLogMapper invocationLogMapper;

    /**
     * 被测服务。
     */
    private AiFeedbackServiceImpl service;

    /**
     * 初始化桩对象。
     */
    @BeforeEach
    void setUp() {
        feedbackMapper = mock(AiFeedbackMapper.class);
        invocationLogMapper = mock(AiInvocationLogMapper.class);
        service = new AiFeedbackServiceImpl(feedbackMapper, invocationLogMapper);
    }

    /**
     * 校验本人成功调用可正常提交反馈，空白原因归一为 null。
     */
    @Test
    void shouldInsertFeedbackForOwnSuccessfulInvocation() {
        when(invocationLogMapper.selectByIdForFeedback(10L)).thenReturn(invocation(10L, 7L, "SUCCESS"));
        when(feedbackMapper.selectByInvocationAndUser(10L, 7L)).thenReturn(null);
        when(feedbackMapper.insertFeedback(any(AiFeedbackDO.class))).thenAnswer(inv -> {
            AiFeedbackDO row = inv.getArgument(0);
            row.setId(101L);
            return 1;
        });

        AiFeedbackSubmitRequest request = new AiFeedbackSubmitRequest();
        request.setInvocationId(10L);
        request.setRating(1);
        request.setReason("   ");

        AiFeedbackVO result = service.submit(7L, request);

        assertEquals(101L, result.id());
        assertEquals(10L, result.invocationId());
        assertEquals(1, result.rating());
        assertNull(result.reason());
    }

    /**
     * 校验重复提交时幂等更新已有记录，不重复插入。
     */
    @Test
    void shouldUpdateExistingFeedbackIdempotently() {
        when(invocationLogMapper.selectByIdForFeedback(10L)).thenReturn(invocation(10L, 7L, "SUCCESS"));
        AiFeedbackDO existing = new AiFeedbackDO();
        existing.setId(55L);
        existing.setInvocationId(10L);
        existing.setUserId(7L);
        existing.setRating(1);
        when(feedbackMapper.selectByInvocationAndUser(10L, 7L)).thenReturn(existing);

        AiFeedbackSubmitRequest request = new AiFeedbackSubmitRequest();
        request.setInvocationId(10L);
        request.setRating(-1);
        request.setReason("推荐菜品不辣要求未满足");

        AiFeedbackVO result = service.submit(7L, request);

        assertEquals(55L, result.id());
        assertEquals(-1, result.rating());
        assertEquals("推荐菜品不辣要求未满足", result.reason());
        verify(feedbackMapper).updateFeedback(55L, -1, "推荐菜品不辣要求未满足");
        verify(feedbackMapper, never()).insertFeedback(any(AiFeedbackDO.class));
    }

    /**
     * 校验并发重复提交撞唯一键时回查并更新为最新评价，不对外抛出 500。
     */
    @Test
    void shouldRecoverFromDuplicateKeyByUpdatingConcurrentRow() {
        when(invocationLogMapper.selectByIdForFeedback(10L)).thenReturn(invocation(10L, 7L, "SUCCESS"));
        AiFeedbackDO concurrent = new AiFeedbackDO();
        concurrent.setId(66L);
        concurrent.setInvocationId(10L);
        concurrent.setUserId(7L);
        concurrent.setRating(1);
        when(feedbackMapper.selectByInvocationAndUser(10L, 7L)).thenReturn(null, concurrent);
        when(feedbackMapper.insertFeedback(any(AiFeedbackDO.class)))
                .thenThrow(new DuplicateKeyException("uk_ai_feedback_invocation_user"));

        AiFeedbackSubmitRequest request = new AiFeedbackSubmitRequest();
        request.setInvocationId(10L);
        request.setRating(-1);
        request.setReason("重复点击");

        AiFeedbackVO result = service.submit(7L, request);

        assertEquals(66L, result.id());
        assertEquals(-1, result.rating());
        verify(feedbackMapper).updateFeedback(66L, -1, "重复点击");
    }

    /**
     * 校验调用记录不存在时返回 404 错误码。
     */
    @Test
    void shouldRejectWhenInvocationNotFound() {
        when(invocationLogMapper.selectByIdForFeedback(99L)).thenReturn(null);
        AiFeedbackSubmitRequest request = new AiFeedbackSubmitRequest();
        request.setInvocationId(99L);
        request.setRating(1);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.submit(7L, request));

        assertEquals(AiErrorCode.FEEDBACK_INVOCATION_NOT_FOUND.code(), exception.getErrorCode().code());
        verifyNoInteractions(feedbackMapper);
    }

    /**
     * 校验对他人调用提交反馈返回 403。
     */
    @Test
    void shouldRejectWhenInvocationBelongsToAnotherUser() {
        when(invocationLogMapper.selectByIdForFeedback(10L)).thenReturn(invocation(10L, 88L, "SUCCESS"));
        AiFeedbackSubmitRequest request = new AiFeedbackSubmitRequest();
        request.setInvocationId(10L);
        request.setRating(1);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.submit(7L, request));

        assertEquals(CommonErrorCode.FORBIDDEN.code(), exception.getErrorCode().code());
        verifyNoInteractions(feedbackMapper);
    }

    /**
     * 校验对失败调用提交反馈返回 400。
     */
    @Test
    void shouldRejectWhenInvocationFailed() {
        when(invocationLogMapper.selectByIdForFeedback(10L)).thenReturn(invocation(10L, 7L, "FAILED"));
        AiFeedbackSubmitRequest request = new AiFeedbackSubmitRequest();
        request.setInvocationId(10L);
        request.setRating(-1);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.submit(7L, request));

        assertEquals(AiErrorCode.FEEDBACK_NOT_ALLOWED.code(), exception.getErrorCode().code());
        verifyNoInteractions(feedbackMapper);
    }

    /**
     * 校验非法的 rating 取值（仅允许 1 或 -1）被拒绝。
     */
    @Test
    void shouldRejectInvalidRating() {
        AiFeedbackSubmitRequest request = new AiFeedbackSubmitRequest();
        request.setInvocationId(10L);
        request.setRating(5);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.submit(7L, request));

        assertEquals(AiErrorCode.INVALID_INPUT.code(), exception.getErrorCode().code());
        verifyNoInteractions(invocationLogMapper);
        verifyNoInteractions(feedbackMapper);
    }

    /**
     * 校验汇总计算整体与分项负面率、原因分布。
     */
    @Test
    void shouldSummarizeFeedbackRatesAndTopReasons() {
        when(feedbackMapper.selectSummary(any(LocalDateTime.class), any(LocalDateTime.class), eq("assistant")))
                .thenReturn(List.of(
                        new AiFeedbackMapper.SummaryRow("assistant", "ollama", "qwen2.5:1.5b", 4L, 3L, 1L),
                        new AiFeedbackMapper.SummaryRow("assistant", "openai-compatible", "qwen-plus", 6L, 4L, 2L)));
        when(feedbackMapper.selectTopNegativeReasons(
                any(LocalDateTime.class), any(LocalDateTime.class), eq("assistant"), anyInt()))
                .thenReturn(List.of(new AiFeedbackMapper.ReasonRow("回答不够具体", 2L)));

        AiFeedbackSummaryResponse summary = service.summarize(7, "ASSISTANT");

        assertEquals(7, summary.days());
        assertEquals("assistant", summary.sceneFilter());
        assertEquals(10L, summary.totalCount());
        assertEquals(7L, summary.positiveCount());
        assertEquals(3L, summary.negativeCount());
        assertEquals(0.3, summary.negativeRate());
        assertEquals(2, summary.items().size());
        assertEquals(0.25, summary.items().get(0).negativeRate());
        assertEquals(1, summary.topReasons().size());
        assertEquals("回答不够具体", summary.topReasons().get(0).reason());
    }

    /**
     * 校验汇总拒绝超范围天数与未知场景编码。
     */
    @Test
    void shouldRejectInvalidSummaryParameters() {
        BusinessException daysEx = assertThrows(BusinessException.class,
                () -> service.summarize(120, null));
        assertEquals(AiErrorCode.INVALID_INPUT.code(), daysEx.getErrorCode().code());

        BusinessException sceneEx = assertThrows(BusinessException.class,
                () -> service.summarize(7, "unknown_scene"));
        assertEquals(AiErrorCode.INVALID_INPUT.code(), sceneEx.getErrorCode().code());
    }

    /**
     * 构造调用审计记录桩。
     *
     * @param id     调用主键
     * @param userId 归属用户编号
     * @param status 状态
     * @return 审计记录
     */
    private AiInvocationLogDO invocation(long id, long userId, String status) {
        AiInvocationLogDO row = new AiInvocationLogDO();
        row.setId(id);
        row.setUserId(userId);
        row.setSceneCode("assistant");
        row.setProvider("ollama");
        row.setModel("qwen2.5:1.5b");
        row.setStatus(status);
        return row;
    }
}
