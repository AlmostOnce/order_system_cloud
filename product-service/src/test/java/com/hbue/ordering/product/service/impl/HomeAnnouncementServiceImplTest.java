package com.hbue.ordering.product.service.impl;

import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.product.mapper.HomeAnnouncementMapper;
import com.hbue.ordering.product.model.HomeAnnouncementDO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 公告删除边界的轻量单元断言，不依赖数据库。
 */
@ExtendWith(MockitoExtension.class)
class HomeAnnouncementServiceImplTest {
    @Mock
    private HomeAnnouncementMapper homeAnnouncementMapper;

    private HomeAnnouncementServiceImpl service;

    /**
     * 构造只依赖公告 Mapper 的服务实例。
     */
    @BeforeEach
    void setUp() {
        service = new HomeAnnouncementServiceImpl(homeAnnouncementMapper);
    }

    /**
     * 发布中的公告仍在学生端展示，必须先下线，不能直接删除。
     */
    @Test
    void deleteRejectsPublishedAnnouncement() {
        when(homeAnnouncementMapper.selectById(3L)).thenReturn(announcement(1));

        assertThrows(BusinessException.class, () -> service.delete(77L, 3L));

        verify(homeAnnouncementMapper, never()).deleteById(3L);
    }

    /**
     * 已下线公告可以物理删除；记录删除后不能再通过重新发布恢复。
     */
    @Test
    void deleteRemovesOfflineAnnouncement() {
        when(homeAnnouncementMapper.selectById(3L)).thenReturn(announcement(2));
        when(homeAnnouncementMapper.deleteById(3L)).thenReturn(1);

        assertDoesNotThrow(() -> service.delete(77L, 3L));

        verify(homeAnnouncementMapper).deleteById(3L);
    }

    /**
     * 建立指定状态的公告记录测试夹具。
     */
    private HomeAnnouncementDO announcement(int status) {
        HomeAnnouncementDO row = new HomeAnnouncementDO();
        row.setAnnouncementId(3L);
        row.setTitle("周末营业时间调整");
        row.setStatus(status);
        return row;
    }
}
