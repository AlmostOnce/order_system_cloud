package com.hbue.ordering.support.service.impl;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.support.assembler.SupportTicketViewAssembler;
import com.hbue.ordering.support.client.SupportAiTicketClient;
import com.hbue.ordering.support.client.vo.AiTicketDraftCommand;
import com.hbue.ordering.support.client.vo.AiTicketDraftResult;
import com.hbue.ordering.support.client.vo.AiTicketSimilarHit;
import com.hbue.ordering.support.client.vo.AiTicketSimilarQuery;
import com.hbue.ordering.support.config.SupportTicketAiProperties;
import com.hbue.ordering.support.mapper.SupportTicketAiDraftMapper;
import com.hbue.ordering.support.mapper.SupportTicketMapper;
import com.hbue.ordering.support.mapper.SupportTicketMessageMapper;
import com.hbue.ordering.support.model.SupportTicketAiDraftDO;
import com.hbue.ordering.support.model.SupportTicketDO;
import com.hbue.ordering.support.service.SupportActor;
import com.hbue.ordering.support.service.SupportScope;
import com.hbue.ordering.support.service.SupportScopeService;
import com.hbue.ordering.support.support.SupportRole;
import com.hbue.ordering.support.vo.SimilarTicketVO;
import com.hbue.ordering.support.vo.TicketAiDraftVO;
import feign.FeignException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 工单 AI 辅助编排服务单元测试（权限复核、草稿人工闸门与幂等）。
 *
 * @author order-system
 * @date 2026-12-24
 */
class SupportTicketAiServiceImplTest {

    private SupportTicketMapper ticketMapper;
    private SupportTicketMessageMapper messageMapper;
    private SupportTicketAiDraftMapper draftMapper;
    private SupportScopeService scopeService;
    private SupportAiTicketClient aiClient;
    private SupportTicketAiProperties properties;
    private SupportTicketAiServiceImpl service;

    private static final String CURRENT_ID = "aaaaaaaa-1111-2222-3333-444444444444";
    private static final String NEAR_ID = "bbbbbbbb-1111-2222-3333-444444444444";
    private static final String OTHER_RESTAURANT_ID = "cccccccc-1111-2222-3333-444444444444";

    @BeforeEach
    void setUp() {
        ticketMapper = mock(SupportTicketMapper.class);
        messageMapper = mock(SupportTicketMessageMapper.class);
        draftMapper = mock(SupportTicketAiDraftMapper.class);
        scopeService = mock(SupportScopeService.class);
        aiClient = mock(SupportAiTicketClient.class);
        properties = new SupportTicketAiProperties();
        properties.validate();

        service = new SupportTicketAiServiceImpl(ticketMapper, messageMapper, draftMapper,
                scopeService, new SupportTicketViewAssembler(
                        mock(com.hbue.ordering.support.service.SupportImageService.class)),
                aiClient, properties, "internal-token");
        when(scopeService.resolve(500L)).thenReturn(new SupportScope(false, List.of(1L)));
        when(messageMapper.selectRecentCustomerMessages(any(), eq(3))).thenReturn(List.of());
    }

    /** 餐厅经理召回候选里混入其它餐厅工单时，必须在返回前被剔除（即使向量库返回了该候选）。 */
    @Test
    void shouldFilterOutCandidatesOutsideActorRestaurantScope() {
        SupportTicketDO current = ticket(10L, CURRENT_ID, 1L);
        SupportTicketDO near = ticket(11L, NEAR_ID, 1L);
        SupportTicketDO forbidden = ticket(12L, OTHER_RESTAURANT_ID, 2L);
        when(ticketMapper.byTicketId(CURRENT_ID)).thenReturn(current);
        when(ticketMapper.byTicketIds(any())).thenReturn(List.of(near, forbidden));
        // 模拟真实 SupportScopeServiceImpl：仅授权餐厅 1 可见，餐厅 2 抛 404 不暴露存在性。
        org.mockito.Mockito.doAnswer(inv -> {
            SupportTicketDO target = inv.getArgument(2);
            if (!Long.valueOf(1L).equals(target.getRestaurantId())) {
                throw new BusinessException(CommonErrorCode.NOT_FOUND, "工单不存在");
            }
            return null;
        }).when(scopeService).requireAccessible(any(), any(), any());

        when(aiClient.similar(eq("internal-token"), any(AiTicketSimilarQuery.class))).thenReturn(
                ApiResponse.success(List.of(
                        new AiTicketSimilarHit(CURRENT_ID, "DINING", 1L, "自己", 1.0),
                        new AiTicketSimilarHit(OTHER_RESTAURANT_ID, "DINING", 2L, "他店问题", 0.9),
                        new AiTicketSimilarHit(NEAR_ID, "DINING", 1L, "本店相似问题", 0.8))));

        SupportActor actor = new SupportActor(500L, Set.of(SupportRole.RESTAURANT_MANAGER), null);
        List<SimilarTicketVO> items = service.similarTickets(actor, CURRENT_ID, 5);

        assertEquals(1, items.size());
        assertEquals(NEAR_ID, items.get(0).ticketId());
        // description 返回业务库权威原文（经脱敏），而不是向量库中的截断召回片段。
        assertEquals("饭菜分量偏少，与标注不符", items.get(0).description());
    }

    /** 已存在 DRAFT 草稿且 force=false 时不重复调用模型；force=true 才重新生成并覆盖。 */
    @Test
    void shouldReuseExistingDraftUnlessForced() {
        SupportTicketDO current = ticket(10L, CURRENT_ID, 1L);
        when(ticketMapper.byTicketId(CURRENT_ID)).thenReturn(current);
        SupportTicketAiDraftDO existing = new SupportTicketAiDraftDO();
        existing.setTicketId(10L);
        existing.setDraftContent("已有草稿内容");
        existing.setSuggestedCategory("HYGIENE");
        existing.setStatus("DRAFT");
        when(draftMapper.byTicketRowId(10L)).thenReturn(existing);

        SupportActor actor = new SupportActor(500L, Set.of(SupportRole.GENERAL_MANAGER), null);
        TicketAiDraftVO cached = service.generateDraft(actor, CURRENT_ID, false);
        assertEquals("已有草稿内容", cached.draftContent());
        verify(aiClient, never()).draft(anyString(), any());

        when(aiClient.draft(eq("internal-token"), any(AiTicketDraftCommand.class))).thenReturn(
                ApiResponse.success(new AiTicketDraftResult("PORTION_PRICE", "新生成的回复草稿", 1, "m", 9L)));
        TicketAiDraftVO regenerated = service.generateDraft(actor, CURRENT_ID, true);
        assertEquals("新生成的回复草稿", regenerated.draftContent());
        assertEquals("分量/价格", regenerated.suggestedCategoryLabel());
        verify(draftMapper).upsertDraft(any(SupportTicketAiDraftDO.class));
    }

    /** 相似向量库不可用时不阻断草稿生成（参考降级为空，草稿仍基于本工单问题生成并落库）。 */
    @Test
    void shouldGenerateDraftWithEmptyReferencesWhenVectorUnavailable() {
        SupportTicketDO current = ticket(10L, CURRENT_ID, 1L);
        when(ticketMapper.byTicketId(CURRENT_ID)).thenReturn(current);
        FeignException down = mock(FeignException.class);
        when(down.status()).thenReturn(503);
        when(aiClient.similar(anyString(), any())).thenThrow(down);

        when(aiClient.draft(eq("internal-token"), any(AiTicketDraftCommand.class))).thenAnswer(inv -> {
            AiTicketDraftCommand cmd = inv.getArgument(1);
            assertTrue(cmd.similarReferences().isEmpty());
            // 手机号必须在发给 AI 的问题文本前被脱敏。
            assertTrue(!cmd.problemText().contains("13812345678"));
            return ApiResponse.success(new AiTicketDraftResult("OTHER", "草稿内容", 1, "m", 1L));
        });
        current.setDescription("饭菜凉了，联系不上商家，电话13812345678");

        TicketAiDraftVO result = service.generateDraft(
                new SupportActor(500L, Set.of(SupportRole.GENERAL_MANAGER), null), CURRENT_ID, true);

        assertNotNull(result);
        verify(draftMapper).upsertDraft(any(SupportTicketAiDraftDO.class));
    }

    /** 已关闭工单拒绝生成新草稿。 */
    @Test
    void shouldRejectDraftForClosedTicket() {
        SupportTicketDO closed = ticket(10L, CURRENT_ID, 1L);
        closed.setStatus("CLOSED");
        when(ticketMapper.byTicketId(CURRENT_ID)).thenReturn(closed);
        when(draftMapper.byTicketRowId(10L)).thenReturn(null);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.generateDraft(new SupportActor(500L, Set.of(SupportRole.GENERAL_MANAGER), null),
                        CURRENT_ID, true));
        assertEquals(CommonErrorCode.CONFLICT.code(), ex.getErrorCode().code());
        verify(aiClient, never()).draft(anyString(), any());
    }

    private SupportTicketDO ticket(long id, String uuid, long restaurantId) {
        SupportTicketDO t = new SupportTicketDO();
        t.setId(id);
        t.setTicketId(uuid);
        t.setType("DINING");
        t.setCategory("OTHER");
        t.setStatus("PENDING");
        t.setRestaurantId(restaurantId);
        t.setDescription("饭菜分量偏少，与标注不符");
        return t;
    }
}
