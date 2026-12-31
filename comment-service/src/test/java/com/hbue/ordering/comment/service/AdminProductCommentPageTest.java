package com.hbue.ordering.comment.service;

import tools.jackson.databind.ObjectMapper;
import com.hbue.ordering.comment.client.CommentWindowClient;
import com.hbue.ordering.comment.mapper.CommentMapper;
import com.hbue.ordering.comment.model.CommentContentDO;
import com.hbue.ordering.comment.model.CommentRowDO;
import com.hbue.ordering.comment.model.ReviewType;
import com.hbue.ordering.comment.repository.CommentContentRepository;
import com.hbue.ordering.comment.service.impl.CommentServiceImpl;
import com.hbue.ordering.comment.vo.AdminProductCommentPageVO;
import com.hbue.ordering.comment.vo.AdminProductCommentVO;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.response.ApiResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 管理端菜品评价分页的范围、游标、名称补全与匿名脱敏回归。
 *
 * <p>这些用例固定四条业务边界：总经理平台范围不限档口；餐厅经理只能按展开后的
 * 可见档口集合查询且跨范围直接拒绝；游标与筛选不匹配必须提示重新加载而不是静默空页；
 * 菜品/档口名称只是展示字段，远程失败降级为空而不阻断评价正文。测试不访问真实数据库、
 * 商品服务或 Redis。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
class AdminProductCommentPageTest {

    /** 评价主表读写 Mock。 */
    private final CommentMapper rows = mock(CommentMapper.class);

    /** 评价正文内容库 Mock。 */
    private final CommentContentRepository contents = mock(CommentContentRepository.class);

    /** 作者头像解析 Mock。 */
    private final AuthorAvatarService authors = mock(AuthorAvatarService.class);

    /** 评价鉴权服务 Mock。 */
    private final ReviewAuthorityService authority = mock(ReviewAuthorityService.class);

    /** 自由评论区汇总 Mock。 */
    private final ReviewDiscussionService discussions = mock(ReviewDiscussionService.class);

    /** 商品服务内部客户端 Mock。 */
    private final CommentWindowClient windowClient = mock(CommentWindowClient.class);

    /** 被测服务；内部令牌固定为测试值。 */
    private final CommentServiceImpl service = new CommentServiceImpl(rows, null, null, null, contents,
            new ObjectMapper(), authors, authority, discussions, windowClient, "internal-token");

    /** 第一条评价公开标识。 */
    private static final String ID_ONE = "11111111-1111-4111-8111-111111111111";

    /** 第二条评价公开标识。 */
    private static final String ID_TWO = "22222222-2222-4222-8222-222222222222";

    /**
     * 默认让头像与讨论汇总返回空映射，单个用例按需覆盖。
     */
    @BeforeEach
    void setUpDefaults() {
        when(authors.resolve(any())).thenReturn(Map.of());
        when(discussions.summarize(eq(ReviewType.COMMENT), any(), isNull())).thenReturn(Map.of());
    }

    /**
     * 总经理平台范围不传档口时查询不限档口，并补全菜品、档口名称与讨论汇总。
     */
    @Test
    void generalManagerListsAllAndEnrichesNames() {
        when(authority.resolveVisibleWindows(9L))
                .thenReturn(new ReviewAuthorityService.VisibleWindowScope(true, Set.of()));
        CommentRowDO row = row(ID_ONE, false, 5L, 2L);
        when(rows.pageAdmin(isNull(), isNull(), isNull(), eq(21), isNull(), isNull()))
                .thenReturn(List.of(row));
        when(contents.byIds(List.of(ID_ONE))).thenReturn(Map.of(ID_ONE,
                new CommentContentDO(ID_ONE, "味道很好", List.of(), List.of("好吃"), Instant.now(), true)));
        when(authors.resolve(List.of(7L))).thenReturn(Map.of(7L, "https://avatar/7.png"));
        when(windowClient.getWindowNames(List.of(2L), "internal-token"))
                .thenReturn(ApiResponse.success(Map.of(2L, "一楼档口")));
        when(windowClient.getProductNames(List.of(5L), "internal-token"))
                .thenReturn(ApiResponse.success(Map.of(5L, "红烧肉")));

        AdminProductCommentPageVO page = service.adminPage(9L, List.of("GENERAL_MANAGER"),
                null, null, 20, null, null);

        verify(authority).requireManagerRole(List.of("GENERAL_MANAGER"));
        assertEquals(1, page.items().size());
        assertFalse(page.hasMore());
        assertNull(page.nextCursor());
        AdminProductCommentVO item = page.items().getFirst();
        assertEquals("红烧肉", item.productName());
        assertEquals("一楼档口", item.windowName());
        assertEquals("张三", item.authorName());
        assertEquals("https://avatar/7.png", item.authorAvatarUrl());
        assertEquals("味道很好", item.content());
        assertEquals(List.of("好吃"), item.tags());
    }

    /**
     * 餐厅经理不传档口时按权限服务返回的可见档口集合查询。
     */
    @Test
    void restaurantManagerQueriesWithinResolvedWindows() {
        when(authority.resolveVisibleWindows(9L))
                .thenReturn(new ReviewAuthorityService.VisibleWindowScope(false, Set.of(2L, 3L)));
        when(rows.pageAdmin(isNull(), eq(Set.of(2L, 3L)), isNull(), eq(21), isNull(), isNull()))
                .thenReturn(List.of());

        AdminProductCommentPageVO page = service.adminPage(9L, List.of("RESTAURANT_MANAGER"),
                null, null, 20, null, null);

        assertTrue(page.items().isEmpty());
        verify(rows).pageAdmin(isNull(), eq(Set.of(2L, 3L)), isNull(), eq(21), isNull(), isNull());
    }

    /**
     * 指定档口越出操作者范围时直接 403，且不触发任何评价查询。
     */
    @Test
    void outOfScopeWindowIsForbiddenBeforeQuery() {
        when(authority.coversWindow(9L, 2L)).thenReturn(false);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.adminPage(9L, List.of("RESTAURANT_MANAGER"), 2L, null, 20, null, null));

        assertEquals(CommonErrorCode.FORBIDDEN, exception.getErrorCode());
        verifyNoInteractions(rows, contents, authors, discussions, windowClient);
    }

    /**
     * 游标不属于当前范围或筛选时返回 400 提示重新加载，而不是返回空页。
     */
    @Test
    void staleOrCrossScopeCursorIsRejected() {
        when(authority.coversWindow(9L, 2L)).thenReturn(true);
        when(rows.countAdminCursor(ID_ONE, 2L, null, 1, null)).thenReturn(0);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.adminPage(9L, List.of("RESTAURANT_MANAGER"), 2L, ID_ONE, 20, 1, null));

        assertEquals(CommonErrorCode.BAD_REQUEST, exception.getErrorCode());
        verify(rows, never()).pageAdmin(any(), any(), any(), eq(21), any(), any());
    }

    /**
     * 图片标记未回填时带图筛选返回 503，避免历史评价静默消失。
     */
    @Test
    void unknownImagesRejectsPhotoFilter() {
        when(authority.resolveVisibleWindows(9L))
                .thenReturn(new ReviewAuthorityService.VisibleWindowScope(true, Set.of()));
        when(rows.hasUnknownImagesAdmin(isNull(), isNull())).thenReturn(true);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.adminPage(9L, List.of("GENERAL_MANAGER"), null, null, 20, null, true));

        assertEquals(CommonErrorCode.SERVICE_UNAVAILABLE, exception.getErrorCode());
        verify(rows, never()).pageAdmin(any(), any(), any(), eq(21), any(), any());
    }

    /**
     * 名称查询失败只降级为空名称，不阻断评价正文返回。
     */
    @Test
    void nameLookupFailureDegradesToNullNames() {
        when(authority.resolveVisibleWindows(9L))
                .thenReturn(new ReviewAuthorityService.VisibleWindowScope(true, Set.of()));
        CommentRowDO row = row(ID_ONE, false, 5L, 2L);
        when(rows.pageAdmin(isNull(), isNull(), isNull(), eq(21), isNull(), isNull()))
                .thenReturn(List.of(row));
        when(contents.byIds(List.of(ID_ONE))).thenReturn(Map.of(ID_ONE,
                new CommentContentDO(ID_ONE, "味道很好", List.of(), List.of("好吃"), Instant.now(), true)));
        when(windowClient.getWindowNames(List.of(2L), "internal-token"))
                .thenThrow(new RuntimeException("product-service down"));
        when(windowClient.getProductNames(List.of(5L), "internal-token"))
                .thenThrow(new RuntimeException("product-service down"));

        AdminProductCommentPageVO page = service.adminPage(9L, List.of("GENERAL_MANAGER"),
                null, null, 20, null, null);

        AdminProductCommentVO item = page.items().getFirst();
        assertNull(item.windowName());
        assertNull(item.productName());
        assertEquals("味道很好", item.content());
        assertEquals(5L, item.productId());
        assertEquals(2L, item.windowId());
    }

    /**
     * 非平台范围展开后没有任何可见档口时直接返回空页，不查库也不调用名称接口。
     */
    @Test
    void emptyVisibleScopeReturnsEmptyPageWithoutQuery() {
        when(authority.resolveVisibleWindows(9L))
                .thenReturn(new ReviewAuthorityService.VisibleWindowScope(false, Set.of()));

        AdminProductCommentPageVO page = service.adminPage(9L, List.of("RESTAURANT_MANAGER"),
                null, null, 20, null, null);

        assertTrue(page.items().isEmpty());
        assertNull(page.nextCursor());
        assertFalse(page.hasMore());
        verifyNoInteractions(rows, windowClient);
    }

    /**
     * 匿名评价保持公开脱敏口径；返回条数超过 limit 时下一页游标取当前页最后一条。
     */
    @Test
    void anonymousReviewIsMaskedAndCursorFollowsLastVisibleItem() {
        when(authority.resolveVisibleWindows(9L))
                .thenReturn(new ReviewAuthorityService.VisibleWindowScope(true, Set.of()));
        CommentRowDO anonymous = row(ID_ONE, true, 5L, 2L);
        CommentRowDO second = row(ID_TWO, false, 5L, 2L);
        when(rows.pageAdmin(isNull(), isNull(), isNull(), eq(2), isNull(), isNull()))
                .thenReturn(List.of(anonymous, second));
        when(contents.byIds(List.of(ID_ONE))).thenReturn(Map.of(ID_ONE,
                new CommentContentDO(ID_ONE, "匿名评价", List.of(), List.of(), Instant.now(), true)));
        when(authors.resolve(List.of(7L))).thenReturn(Map.of(7L, "https://avatar/7.png"));

        AdminProductCommentPageVO page = service.adminPage(9L, List.of("GENERAL_MANAGER"),
                null, null, 1, null, null);

        assertTrue(page.hasMore());
        assertEquals(ID_ONE, page.nextCursor());
        AdminProductCommentVO item = page.items().getFirst();
        assertNotNull(item);
        assertEquals("张*", item.authorName());
        assertEquals("", item.authorAvatarUrl());
        assertEquals(1, page.items().size());
    }

    /**
     * 构造一条固定时间与作者的菜品评价元数据。
     */
    private static CommentRowDO row(String id, boolean anonymous, Long productId, Long windowId) {
        return new CommentRowDO(id, 7L, "张三", 3L, productId, windowId, 5, "request-key",
                "request-hash", LocalDateTime.of(2026, 12, 30, 10, 0), false, anonymous);
    }
}
