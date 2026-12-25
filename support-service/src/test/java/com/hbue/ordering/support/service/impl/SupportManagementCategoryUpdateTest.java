package com.hbue.ordering.support.service.impl;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.support.assembler.SupportTicketViewAssembler;
import com.hbue.ordering.support.client.SupportNotificationClient;
import com.hbue.ordering.support.dto.SupportCategoryUpdateRequest;
import com.hbue.ordering.support.event.SupportTicketIndexEvent;
import com.hbue.ordering.support.mapper.SupportTicketAiDraftMapper;
import com.hbue.ordering.support.mapper.SupportTicketMapper;
import com.hbue.ordering.support.mapper.SupportTicketMessageMapper;
import com.hbue.ordering.support.model.SupportTicketDO;
import com.hbue.ordering.support.service.SupportActor;
import com.hbue.ordering.support.service.SupportImageService;
import com.hbue.ordering.support.service.SupportScope;
import com.hbue.ordering.support.service.SupportScopeService;
import com.hbue.ordering.support.support.SupportRole;
import com.hbue.ordering.support.vo.SupportManagementTicketVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 管理端人工确认修改工单分类单元测试。
 *
 * <p>覆盖分类采纳与人工调整的闸门：分类必须属于工单自身类型、已关闭工单不可改、
 * 同分类重复提交幂等不重复发索引事件、真正修改后触发索引刷新事件。
 * 全部依赖用 Mockito 桩替代，不连接数据库或 Milvus。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
class SupportManagementCategoryUpdateTest {

    private SupportTicketMapper ticketMapper;
    private SupportTicketMessageMapper messageMapper;
    private SupportTicketViewAssembler viewAssembler;
    private SupportScopeService scopeService;
    private ApplicationEventPublisher eventPublisher;
    private SupportManagementServiceImpl service;

    private static final String TICKET_ID = "aaaaaaaa-1111-2222-3333-444444444444";

    @BeforeEach
    void setUp() {
        ticketMapper = mock(SupportTicketMapper.class);
        messageMapper = mock(SupportTicketMessageMapper.class);
        viewAssembler = mock(SupportTicketViewAssembler.class);
        scopeService = mock(SupportScopeService.class);
        eventPublisher = mock(ApplicationEventPublisher.class);
        service = new SupportManagementServiceImpl(
                ticketMapper, messageMapper, mock(SupportImageService.class), viewAssembler,
                scopeService, mock(SupportNotificationClient.class), "token",
                mock(SupportTicketAiDraftMapper.class), eventPublisher);
        when(scopeService.resolve(500L)).thenReturn(new SupportScope(false, List.of(1L)));
    }

    /** 采纳 AI 建议或人工选择合法分类：写库并发布索引刷新事件。 */
    @Test
    void shouldUpdateCategoryAndPublishIndexEvent() {
        SupportTicketDO ticket = ticket("PENDING");
        when(ticketMapper.byTicketId(TICKET_ID)).thenReturn(ticket);
        SupportTicketDO reloaded = ticket("PENDING");
        reloaded.setCategory("HYGIENE");
        when(ticketMapper.selectById(10L)).thenReturn(reloaded);
        when(ticketMapper.updateCategory(10L, "HYGIENE")).thenReturn(1);
        when(messageMapper.timelineForStaff(10L)).thenReturn(List.of());
        SupportManagementTicketVO vo = mock(SupportManagementTicketVO.class);
        when(viewAssembler.toManagement(reloaded, List.of())).thenReturn(vo);

        SupportCategoryUpdateRequest req = new SupportCategoryUpdateRequest();
        req.setCategory(" HYGIENE ");
        SupportManagementTicketVO result = service.updateCategory(actor(), TICKET_ID, req);

        assertSame(vo, result);
        verify(ticketMapper).updateCategory(10L, "HYGIENE");
        verify(eventPublisher).publishEvent(any(SupportTicketIndexEvent.class));
    }

    /** 跨类型分类（用餐工单传闪退）必须拒绝为 400，不写库也不发事件。 */
    @Test
    void shouldRejectMismatchedCategoryType() {
        when(ticketMapper.byTicketId(TICKET_ID)).thenReturn(ticket("PENDING"));

        SupportCategoryUpdateRequest req = new SupportCategoryUpdateRequest();
        req.setCategory("CRASH");
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.updateCategory(actor(), TICKET_ID, req));

        assertEquals(CommonErrorCode.BAD_REQUEST.code(), ex.getErrorCode().code());
        verify(ticketMapper, never()).updateCategory(anyLong(), anyString());
        verify(eventPublisher, never()).publishEvent(any());
    }

    /** 与当前分类相同的重复提交幂等返回详情，不重复更新或发索引事件。 */
    @Test
    void shouldBeIdempotentWhenCategoryUnchanged() {
        SupportTicketDO ticket = ticket("PENDING");
        ticket.setCategory("HYGIENE");
        when(ticketMapper.byTicketId(TICKET_ID)).thenReturn(ticket);
        when(ticketMapper.selectById(10L)).thenReturn(ticket);
        when(messageMapper.timelineForStaff(10L)).thenReturn(List.of());
        when(viewAssembler.toManagement(ticket, List.of())).thenReturn(mock(SupportManagementTicketVO.class));

        SupportCategoryUpdateRequest req = new SupportCategoryUpdateRequest();
        req.setCategory("HYGIENE");
        service.updateCategory(actor(), TICKET_ID, req);

        verify(ticketMapper, never()).updateCategory(anyLong(), anyString());
        verify(eventPublisher, never()).publishEvent(any());
    }

    /** 已关闭工单拒绝改分类，返回 409。 */
    @Test
    void shouldRejectClosedTicket() {
        when(ticketMapper.byTicketId(TICKET_ID)).thenReturn(ticket("CLOSED"));

        SupportCategoryUpdateRequest req = new SupportCategoryUpdateRequest();
        req.setCategory("HYGIENE");
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.updateCategory(actor(), TICKET_ID, req));

        assertEquals(CommonErrorCode.CONFLICT.code(), ex.getErrorCode().code());
        verify(ticketMapper, never()).updateCategory(anyLong(), anyString());
    }

    private SupportActor actor() {
        return new SupportActor(500L, Set.of(SupportRole.RESTAURANT_MANAGER), null);
    }

    private SupportTicketDO ticket(String status) {
        SupportTicketDO t = new SupportTicketDO();
        t.setId(10L);
        t.setTicketId(TICKET_ID);
        t.setType("DINING");
        t.setCategory("OTHER");
        t.setStatus(status);
        t.setRestaurantId(1L);
        t.setDescription("饭菜分量偏少");
        return t;
    }
}
