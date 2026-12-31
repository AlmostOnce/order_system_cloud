package com.hbue.ordering.comment.controller;

import com.hbue.ordering.comment.client.CommentWindowClient;
import com.hbue.ordering.comment.client.vo.CommentWindowInfoVO;
import com.hbue.ordering.comment.mapper.ReviewDiscussionMapper;
import com.hbue.ordering.comment.model.ReviewDiscussionDO;
import com.hbue.ordering.comment.service.ReviewDiscussionService;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.security.InternalScopeTokenVerifier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 评论举报处置内部接口契约测试。
 *
 * <p>内部接口只允许携带正确内部令牌的调用方访问：来源反查在商品服务失败或档口归属
 * 缺失时必须返回 503，让用户服务把来源记为 NULL 而不是写入错误餐厅；隐藏接口只做
 * 委派，状态机与审计由业务服务负责。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
class CommentModerationInternalControllerTest {

    /** 测试使用的内部令牌。 */
    private static final String TOKEN = "internal-secret";

    /** 测试讨论标识。 */
    private static final String DISCUSSION_ID = "11111111-1111-4111-8111-111111111111";

    /** 评论表 Mock。 */
    private final ReviewDiscussionMapper discussions = mock(ReviewDiscussionMapper.class);

    /** 档口客户端 Mock。 */
    private final CommentWindowClient windowClient = mock(CommentWindowClient.class);

    /** 评论业务服务 Mock。 */
    private final ReviewDiscussionService service = mock(ReviewDiscussionService.class);

    /** 使用真实令牌校验器，同时验证内部凭据门禁。 */
    private final CommentModerationInternalController controller = new CommentModerationInternalController(
            new InternalScopeTokenVerifier(TOKEN), discussions, windowClient, service, TOKEN);

    /** 用例间清理 mock 调用记录。 */
    @BeforeEach
    void resetMocks() {
        reset(discussions, windowClient, service);
    }

    /**
     * 来源反查成功：返回讨论冗余窗口编号与商品服务给出的餐厅编号。
     */
    @Test
    void resolvesWindowAndRestaurantSource() {
        when(discussions.byId(DISCUSSION_ID)).thenReturn(row(5L));
        when(windowClient.getWindow(5L, TOKEN))
                .thenReturn(ApiResponse.success(new CommentWindowInfoVO(5L, 20L)));

        ApiResponse<Map<String, Long>> response = controller.source(TOKEN, DISCUSSION_ID);

        assertEquals(Long.valueOf(5L), response.getData().get("windowId"));
        assertEquals(Long.valueOf(20L), response.getData().get("restaurantId"));
    }

    /**
     * 讨论不存在返回 404，调用方据此把来源记 NULL。
     */
    @Test
    void sourceReturnsNotFoundWhenDiscussionMissing() {
        when(discussions.byId(DISCUSSION_ID)).thenReturn(null);

        BusinessException error = assertThrows(BusinessException.class,
                () -> controller.source(TOKEN, DISCUSSION_ID));

        assertEquals(CommonErrorCode.NOT_FOUND, error.getErrorCode());
        verify(windowClient, never()).getWindow(org.mockito.ArgumentMatchers.anyLong(), anyString());
    }

    /**
     * 商品服务返回空档口或抛出异常时按 503 fail-closed，不猜测餐厅归属。
     */
    @Test
    void sourceFailsClosedWhenWindowLookupFails() {
        when(discussions.byId(DISCUSSION_ID)).thenReturn(row(5L));
        when(windowClient.getWindow(5L, TOKEN)).thenReturn(ApiResponse.success(null));

        BusinessException missing = assertThrows(BusinessException.class,
                () -> controller.source(TOKEN, DISCUSSION_ID));
        assertEquals(CommonErrorCode.SERVICE_UNAVAILABLE, missing.getErrorCode());

        reset(windowClient);
        when(windowClient.getWindow(5L, TOKEN)).thenThrow(new IllegalStateException("product-service down"));
        BusinessException unavailable = assertThrows(BusinessException.class,
                () -> controller.source(TOKEN, DISCUSSION_ID));
        assertEquals(CommonErrorCode.SERVICE_UNAVAILABLE, unavailable.getErrorCode());
    }

    /**
     * 内部令牌错误时两个接口都直接 401，不读取任何数据。
     */
    @Test
    void rejectsInvalidInternalToken() {
        BusinessException sourceError = assertThrows(BusinessException.class,
                () -> controller.source("wrong", DISCUSSION_ID));
        assertEquals(CommonErrorCode.UNAUTHORIZED, sourceError.getErrorCode());

        BusinessException hideError = assertThrows(BusinessException.class,
                () -> controller.hide("wrong", DISCUSSION_ID,
                        new CommentModerationInternalController.HideDiscussionRequest("REPORT:7", 9L)));
        assertEquals(CommonErrorCode.UNAUTHORIZED, hideError.getErrorCode());
        verify(discussions, never()).byId(anyString());
        verify(service, never()).hideForReport(org.mockito.ArgumentMatchers.anyLong(), anyString(), anyString());
    }

    /**
     * 隐藏接口把来源与操作者原样透传给业务服务，参数缺失返回 400。
     */
    @Test
    void hideDelegatesToServiceAndRejectsMissingBody() {
        controller.hide(TOKEN, DISCUSSION_ID,
                new CommentModerationInternalController.HideDiscussionRequest("REPORT:7", 9L));
        verify(service).hideForReport(9L, "REPORT:7", DISCUSSION_ID);

        BusinessException missing = assertThrows(BusinessException.class,
                () -> controller.hide(TOKEN, DISCUSSION_ID, null));
        assertEquals(CommonErrorCode.BAD_REQUEST, missing.getErrorCode());
    }

    /**
     * 构造指定所属窗口的讨论行。
     *
     * @param windowId 评价所属档口编号
     * @return 评论行
     */
    private static ReviewDiscussionDO row(Long windowId) {
        return new ReviewDiscussionDO(DISCUSSION_ID, "COMMENT", "review-1", windowId, DISCUSSION_ID, null, 1,
                7L, "CUSTOMER", "同学", "评论正文", 1, 1, "request-key", LocalDateTime.now(), null);
    }
}
