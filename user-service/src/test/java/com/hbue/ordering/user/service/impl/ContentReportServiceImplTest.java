package com.hbue.ordering.user.service.impl;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.core.scope.UserScopeSnapshot;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.user.client.AdminReportNotificationClient;
import com.hbue.ordering.user.client.CommentAuthorClient;
import com.hbue.ordering.user.client.CommentSourceClient;
import com.hbue.ordering.user.client.vo.CommentHideRequest;
import com.hbue.ordering.user.dto.request.ResolveReportRequest;
import com.hbue.ordering.user.dto.request.SubmitReportRequest;
import com.hbue.ordering.user.mapper.ContentReportMapper;
import com.hbue.ordering.user.mapper.UserMapper;
import com.hbue.ordering.user.model.ContentReportDO;
import com.hbue.ordering.user.model.ReportTargetSnapshot;
import com.hbue.ordering.user.service.ReportOperatorScope;
import com.hbue.ordering.user.service.UserDataScopeService;
import com.hbue.ordering.user.service.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 举报受理的来源固化、可见范围与处置动作业务测试（G3）。
 *
 * <p>锁定四类边界：评论类举报在提交时固化来源档口与餐厅；经理类受理方只受理
 * 评论类且限定在自己的数据范围内；隐藏评论先执行、成功后才改状态；头像与昵称
 * 处置只归系统管理员，越出范围的举报一律拒绝。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
@ExtendWith(MockitoExtension.class)
class ContentReportServiceImplTest {

    private static final Long OPERATOR_ID = 1L;
    private static final Long REPORTER_ID = 11L;
    private static final String INTERNAL_TOKEN = "internal-token";
    private static final String DISCUSSION_ID = "discussion-1";

    @Mock
    private ContentReportMapper reportMapper;

    @Mock
    private UserMapper userMapper;

    @Mock
    private AdminReportNotificationClient notificationClient;

    @Mock
    private CommentAuthorClient commentAuthorClient;

    @Mock
    private CommentSourceClient commentSourceClient;

    @Mock
    private UserDataScopeService dataScopeService;

    @Mock
    private UserService userService;

    private ContentReportServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new ContentReportServiceImpl(
                reportMapper,
                userMapper,
                notificationClient,
                commentAuthorClient,
                commentSourceClient,
                dataScopeService,
                userService,
                INTERNAL_TOKEN
        );
    }

    @Test
    void 提交评论举报时固化来源档口与餐厅() {
        stubSubmitBasics();
        when(commentSourceClient.findSource(INTERNAL_TOKEN, DISCUSSION_ID))
                .thenReturn(ApiResponse.success(Map.of("windowId", 7L, "restaurantId", 3L)));

        service.submit(REPORTER_ID, submitCommentRequest());

        ArgumentCaptor<ContentReportDO> captor = ArgumentCaptor.forClass(ContentReportDO.class);
        verify(reportMapper).insert(captor.capture());
        assertEquals(7L, captor.getValue().getSourceWindowId());
        assertEquals(3L, captor.getValue().getSourceRestaurantId());
    }

    @Test
    void 来源反查失败时举报照常受理且来源留空() {
        stubSubmitBasics();
        when(commentSourceClient.findSource(INTERNAL_TOKEN, DISCUSSION_ID))
                .thenThrow(new IllegalStateException("评论服务不可用"));

        service.submit(REPORTER_ID, submitCommentRequest());

        ArgumentCaptor<ContentReportDO> captor = ArgumentCaptor.forClass(ContentReportDO.class);
        verify(reportMapper).insert(captor.capture());
        assertNull(captor.getValue().getSourceWindowId());
        assertNull(captor.getValue().getSourceRestaurantId());
    }

    @Test
    void 头像类举报不反查来源() {
        stubSubmitBasics();

        service.submit(REPORTER_ID, new SubmitReportRequest(
                "AVATAR", "avatar-url", "ABUSE", "头像快照", DISCUSSION_ID, "说明"));

        verifyNoInteractions(commentSourceClient);
    }

    @Test
    void 食堂经理只受理本餐厅来源的评论类举报() {
        when(dataScopeService.loadSnapshot(OPERATOR_ID))
                .thenReturn(new UserScopeSnapshot(OPERATOR_ID, false, Set.of(), Set.of(3L)));

        service.list(null, null, ReportOperatorScope.of(OPERATOR_ID, List.of("RESTAURANT_MANAGER")));

        verify(reportMapper).selectAggregates(
                null,
                null,
                "COMMENT",
                true,
                List.of(3L),
                null
        );
    }

    @Test
    void 没有任何数据范围的经理看不到任何举报() {
        when(dataScopeService.loadSnapshot(OPERATOR_ID))
                .thenReturn(new UserScopeSnapshot(OPERATOR_ID, false, Set.of(), Set.of()));

        List<?> items = service.list(null, null, ReportOperatorScope.of(OPERATOR_ID, List.of("RESTAURANT_MANAGER")));

        assertEquals(0, items.size());
        verify(reportMapper, never()).selectAggregates(any(), any(), any(), anyBoolean(), any(), any());
    }

    @Test
    void 系统管理员看到全部类型与全部数据() {
        service.list(null, null, ReportOperatorScope.of(OPERATOR_ID, List.of("SYSTEM_ADMIN")));

        verify(reportMapper).selectAggregates(null, null, null, false, null, null);
    }

    @Test
    void 隐藏评论成功后状态改为已处置() {
        stubTargetSnapshot(3L);
        when(commentSourceClient.hideDiscussion(eq(INTERNAL_TOKEN), eq(DISCUSSION_ID), any(CommentHideRequest.class)))
                .thenReturn(ApiResponse.success(null));
        when(reportMapper.updateStatusByTarget("COMMENT", DISCUSSION_ID, "RESOLVED", OPERATOR_ID))
                .thenReturn(1);

        service.resolve(
                new ResolveReportRequest("COMMENT", DISCUSSION_ID, "RESOLVED", "HIDE_COMMENT"),
                ReportOperatorScope.of(OPERATOR_ID, List.of("RESTAURANT_MANAGER"))
        );

        verify(commentSourceClient).hideDiscussion(
                eq(INTERNAL_TOKEN),
                eq(DISCUSSION_ID),
                any(CommentHideRequest.class)
        );
        verify(reportMapper).updateStatusByTarget("COMMENT", DISCUSSION_ID, "RESOLVED", OPERATOR_ID);
    }

    @Test
    void 隐藏评论失败时状态保持不变() {
        stubTargetSnapshot(3L);
        when(commentSourceClient.hideDiscussion(eq(INTERNAL_TOKEN), eq(DISCUSSION_ID), any(CommentHideRequest.class)))
                .thenThrow(new IllegalStateException("评论服务不可用"));

        BusinessException exception = assertThrows(BusinessException.class, () -> service.resolve(
                new ResolveReportRequest("COMMENT", DISCUSSION_ID, "RESOLVED", "HIDE_COMMENT"),
                ReportOperatorScope.of(OPERATOR_ID, List.of("RESTAURANT_MANAGER"))
        ));

        assertEquals(CommonErrorCode.SERVICE_UNAVAILABLE.code(), exception.getErrorCode().code());
        verify(reportMapper, never()).updateStatusByTarget(anyString(), anyString(), anyString(), anyLong());
    }

    @Test
    void 经理不能处置头像类举报() {
        // 平台范围的经理能看到全部评论类举报，但头像类仍不在其受理范围内。
        when(reportMapper.selectLatestTarget("AVATAR", "avatar-url")).thenReturn(avatarSnapshot());
        when(dataScopeService.loadSnapshot(OPERATOR_ID))
                .thenReturn(new UserScopeSnapshot(OPERATOR_ID, true, Set.of(), Set.of()));

        BusinessException exception = assertThrows(BusinessException.class, () -> service.resolve(
                new ResolveReportRequest("AVATAR", "avatar-url", "RESOLVED", "RESET_AVATAR"),
                ReportOperatorScope.of(OPERATOR_ID, List.of("RESTAURANT_MANAGER"))
        ));

        assertEquals(CommonErrorCode.FORBIDDEN.code(), exception.getErrorCode().code());
        verifyNoInteractions(userService);
    }

    @Test
    void 经理不能对评论举报触发重置头像() {
        stubTargetSnapshot(3L);

        BusinessException exception = assertThrows(BusinessException.class, () -> service.resolve(
                new ResolveReportRequest("COMMENT", DISCUSSION_ID, "RESOLVED", "RESET_AVATAR"),
                ReportOperatorScope.of(OPERATOR_ID, List.of("RESTAURANT_MANAGER"))
        ));

        assertEquals(CommonErrorCode.FORBIDDEN.code(), exception.getErrorCode().code());
        verifyNoInteractions(userService);
    }

    @Test
    void 越出数据范围的举报不可处置() {
        stubTargetSnapshot(9L);

        BusinessException exception = assertThrows(BusinessException.class, () -> service.resolve(
                new ResolveReportRequest("COMMENT", DISCUSSION_ID, "RESOLVED", "HIDE_COMMENT"),
                ReportOperatorScope.of(OPERATOR_ID, List.of("RESTAURANT_MANAGER"))
        ));

        assertEquals(CommonErrorCode.FORBIDDEN.code(), exception.getErrorCode().code());
        verifyNoInteractions(commentSourceClient);
    }

    /** 举报提交路径上的公共桩：未重复举报、作者未定位、有可接收的管理员。 */
    private void stubSubmitBasics() {
        when(reportMapper.countByReporterAndTarget(anyLong(), anyString(), anyString())).thenReturn(0L);
        when(commentAuthorClient.findAuthor(anyString(), anyString()))
                .thenReturn(ApiResponse.success(Map.of()));
        when(userMapper.selectActiveSystemAdminIds()).thenReturn(List.of(5L));
        when(notificationClient.sendAdminReport(anyString(), any())).thenReturn(ApiResponse.success(null));
    }

    /** 评论举报的提交请求体。 */
    private SubmitReportRequest submitCommentRequest() {
        return new SubmitReportRequest("COMMENT", DISCUSSION_ID, "ABUSE", "评论快照", null, "说明");
    }

    /**
     * 头像类举报的快照：头像举报没有来源餐厅，作者可定位。
     *
     * @return 头像举报快照
     */
    private ReportTargetSnapshot avatarSnapshot() {
        ReportTargetSnapshot snapshot = new ReportTargetSnapshot();
        snapshot.setReportId(89L);
        snapshot.setTargetUserUuid("uuid-1");
        return snapshot;
    }

    /**
     * 桩住目标快照：来源餐厅可指定，用于验证范围校验。
     *
     * @param sourceRestaurantId 来源餐厅编号
     */
    private void stubTargetSnapshot(Long sourceRestaurantId) {
        ReportTargetSnapshot snapshot = new ReportTargetSnapshot();
        snapshot.setReportId(88L);
        snapshot.setTargetUserUuid("uuid-1");
        snapshot.setSourceWindowId(7L);
        snapshot.setSourceRestaurantId(sourceRestaurantId);
        when(reportMapper.selectLatestTarget("COMMENT", DISCUSSION_ID)).thenReturn(snapshot);
        when(dataScopeService.loadSnapshot(OPERATOR_ID))
                .thenReturn(new UserScopeSnapshot(OPERATOR_ID, false, Set.of(), Set.of(3L)));
    }
}
