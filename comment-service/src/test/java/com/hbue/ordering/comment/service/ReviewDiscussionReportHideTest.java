package com.hbue.ordering.comment.service;

import com.hbue.ordering.comment.client.CommentNotificationClient;
import com.hbue.ordering.comment.mapper.CommentMapper;
import com.hbue.ordering.comment.mapper.ReviewDiscussionMapper;
import com.hbue.ordering.comment.mapper.WindowReviewMapper;
import com.hbue.ordering.comment.model.ReviewDiscussionDO;
import com.hbue.ordering.comment.service.impl.ReviewDiscussionServiceImpl;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.web.audit.ManagementAuditLogger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 举报处置隐藏讨论的业务边界与审计测试。
 *
 * <p>内部隐藏接口不依赖登录上下文，角色与数据范围由调用方用户服务校验；本测试钉住
 * 评论服务自身必须坚持的状态机与审计事实：已发布条件更新、已隐藏幂等成功、作者已撤回
 * 拒绝覆盖、来源必须是 {@code REPORT:<reportId>}，并且每次调用都要把操作者、来源与
 * 讨论标识写入 {@code DISCUSSION_HIDE} 审计。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
class ReviewDiscussionReportHideTest {

    /** 测试使用的评论公开标识。 */
    private static final String DISCUSSION_ID = "11111111-1111-4111-8111-111111111111";

    /** 测试使用的操作者用户编号。 */
    private static final long OPERATOR_ID = 9L;

    /** 合法的举报处置来源。 */
    private static final String REPORT_SOURCE = "REPORT:321";

    /** 评论表 Mock。 */
    private final ReviewDiscussionMapper discussions = mock(ReviewDiscussionMapper.class);

    /** 管理审计记录器 Mock。 */
    private final ManagementAuditLogger auditLogger = mock(ManagementAuditLogger.class);

    /** 被测评论业务服务；隐藏路径不需要的协作对象传 null，构造器只做字段赋值。 */
    private final ReviewDiscussionServiceImpl service = new ReviewDiscussionServiceImpl(
            discussions,
            mock(CommentMapper.class),
            mock(WindowReviewMapper.class),
            mock(AuthorAvatarService.class),
            mock(DiscussionEligibilityService.class),
            mock(ReviewAuthorityService.class),
            mock(DiscussionGuard.class),
            mock(CommentNotificationClient.class),
            "internal-token",
            auditLogger);

    /** 每个用例前清空 mock 调用记录，避免相互影响。 */
    @BeforeEach
    void resetMocks() {
        org.mockito.Mockito.reset(discussions, auditLogger);
    }

    /**
     * 已发布评论被隐藏：条件更新成功后写成功审计，快照中带来源与举报单号。
     */
    @Test
    void hidesPublishedDiscussionAndRecordsAudit() {
        when(discussions.byId(DISCUSSION_ID)).thenReturn(row(1));
        when(discussions.hide(DISCUSSION_ID)).thenReturn(1);

        service.hideForReport(OPERATOR_ID, REPORT_SOURCE, DISCUSSION_ID);

        verify(discussions).hide(DISCUSSION_ID);
        ArgumentCaptor<Object> before = ArgumentCaptor.forClass(Object.class);
        ArgumentCaptor<Object> after = ArgumentCaptor.forClass(Object.class);
        verify(auditLogger).record(eq(OPERATOR_ID), eq("DISCUSSION_HIDE"), eq("DISCUSSION"),
                eq(DISCUSSION_ID), before.capture(), after.capture(), eq(true));

        Map<?, ?> beforeMap = (Map<?, ?>) before.getValue();
        assertEquals(1, beforeMap.get("status"));
        assertEquals("REPORT:321", beforeMap.get("source"));
        assertEquals("321", beforeMap.get("reportId"));

        Map<?, ?> afterMap = (Map<?, ?>) after.getValue();
        assertEquals(3, afterMap.get("status"));
        assertEquals("REPORT:321", afterMap.get("source"));
        assertEquals("321", afterMap.get("reportId"));
        assertEquals(false, afterMap.get("alreadyHidden"));
    }

    /**
     * 已隐藏评论重复处置：不再触发 UPDATE，按幂等成功并审计 alreadyHidden=true。
     */
    @Test
    void alreadyHiddenIsIdempotentAndAudited() {
        when(discussions.byId(DISCUSSION_ID)).thenReturn(row(3));

        service.hideForReport(OPERATOR_ID, REPORT_SOURCE, DISCUSSION_ID);

        verify(discussions, never()).hide(anyString());
        ArgumentCaptor<Object> after = ArgumentCaptor.forClass(Object.class);
        verify(auditLogger).record(eq(OPERATOR_ID), eq("DISCUSSION_HIDE"), eq("DISCUSSION"),
                eq(DISCUSSION_ID), any(), after.capture(), eq(true));
        assertEquals(true, ((Map<?, ?>) after.getValue()).get("alreadyHidden"));
    }

    /**
     * 作者已撤回的评论（status=2）不能被举报处置覆盖为隐藏，必须返回冲突并审计失败。
     */
    @Test
    void revokedDiscussionIsRejectedAndAuditedAsFailure() {
        when(discussions.byId(DISCUSSION_ID)).thenReturn(row(2));

        BusinessException error = assertThrows(BusinessException.class,
                () -> service.hideForReport(OPERATOR_ID, REPORT_SOURCE, DISCUSSION_ID));

        assertEquals(CommonErrorCode.CONFLICT, error.getErrorCode());
        verify(discussions, never()).hide(anyString());
        verify(auditLogger).record(eq(OPERATOR_ID), eq("DISCUSSION_HIDE"), eq("DISCUSSION"),
                eq(DISCUSSION_ID), any(), any(), eq(false), eq(CommonErrorCode.CONFLICT.code()));
    }

    /**
     * 来源格式不合法时在读取评论前直接拒绝，避免脏来源写入审计。
     */
    @Test
    void rejectsInvalidReportSourceBeforeTouchingStore() {
        for (String source : new String[]{null, "", "OTHER:1", "REPORT:", "REPORT:abc", "REPORT:0", "REPORT:-1"}) {
            BusinessException error = assertThrows(BusinessException.class,
                    () -> service.hideForReport(OPERATOR_ID, source, DISCUSSION_ID));
            assertEquals(CommonErrorCode.BAD_REQUEST, error.getErrorCode());
        }
        verifyNoInteractions(discussions, auditLogger);
    }

    /**
     * 构造指定状态的评论行，字段值用于审计快照断言。
     *
     * @param status 评论状态：1 已发布、2 已撤回、3 已屏蔽
     * @return 评论行
     */
    private static ReviewDiscussionDO row(int status) {
        return new ReviewDiscussionDO(DISCUSSION_ID, "COMMENT", "review-1", 5L, DISCUSSION_ID, null, 1,
                7L, "CUSTOMER", "同学", "评论正文", status, 1, "request-key", LocalDateTime.now(), null);
    }
}
