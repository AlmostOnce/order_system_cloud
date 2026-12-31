package com.hbue.ordering.comment.service;

import tools.jackson.databind.ObjectMapper;
import com.hbue.ordering.comment.mapper.CommentMapper;
import com.hbue.ordering.comment.mapper.WindowReviewMapper;
import com.hbue.ordering.comment.service.impl.CommentServiceImpl;
import com.hbue.ordering.comment.service.impl.WindowReviewServiceImpl;
import com.hbue.ordering.common.core.exception.BusinessException;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

/**
 * 两种评价共用筛选语义；非法分数必须在数据库查询之前拒绝。
 */
class ReviewScoreFilterTest {
    @Test
    void onlyOneAndFiveAreAcceptedAndPageRemainsBounded() {
        var comments = mock(CommentMapper.class);
        var windows = mock(WindowReviewMapper.class);
        var avatars = mock(AuthorAvatarService.class);
        var service = new CommentServiceImpl(comments, null, null, null, null, new ObjectMapper(), avatars,
                mock(ReviewAuthorityService.class), mock(ReviewDiscussionService.class), null, "");
        var shops = new WindowReviewServiceImpl(windows, null, null, new ObjectMapper(), avatars,
                mock(ReviewAuthorityService.class), mock(ReviewDiscussionService.class));
        for (int score : new int[]{0, 2, 3, 4, 6}) {
            assertThrows(BusinessException.class, () -> service.page(null, 1L, null, 20, score, null));
            assertThrows(BusinessException.class, () -> shops.page(null, 1L, null, 20, score, null));
        }
        verifyNoInteractions(comments, windows);
        for (Integer score : new Integer[]{null, 1, 5}) {
            when(comments.pageByProduct(1L, null, 21, score, null)).thenReturn(List.of());
            when(windows.pageByWindow(1L, null, 21, score, null)).thenReturn(List.of());
            assertFalse(service.page(null, 1L, null, 20, score, null).hasMore());
            assertFalse(shops.page(null, 1L, null, 20, score, null).hasMore());
            verify(comments).pageByProduct(1L, null, 21, score, null);
            verify(windows).pageByWindow(1L, null, 21, score, null);
        }
    }

    /**
     * 未回填的旧记录不能在有图分类中悄悄消失。
     */
    @Test
    void unknownImageMetadataRejectsPhotoFilterInsteadOfReturningFalseEmpty() {
        var rows = mock(CommentMapper.class);
        when(rows.hasUnknownImages(null, 7L)).thenReturn(true);
        var service = new CommentServiceImpl(rows, null, null, null, null, new ObjectMapper(), null,
                mock(ReviewAuthorityService.class), mock(ReviewDiscussionService.class), null, "");
        assertThrows(BusinessException.class, () -> service.page(null, 7L, null, 20, null, true));
        verify(rows).hasUnknownImages(null, 7L);
        verifyNoMoreInteractions(rows);
    }
}
