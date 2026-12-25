package com.hbue.ordering.support.client;

import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.support.client.vo.AiTicketDraftCommand;
import com.hbue.ordering.support.client.vo.AiTicketDraftResult;
import com.hbue.ordering.support.client.vo.AiTicketIndexCommand;
import com.hbue.ordering.support.client.vo.AiTicketIndexResult;
import com.hbue.ordering.support.client.vo.AiTicketSimilarHit;
import com.hbue.ordering.support.client.vo.AiTicketSimilarQuery;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;

import java.util.List;

/**
 * ai-service 工单 AI 内部接口客户端。
 *
 * <p>仅走服务发现直连 ai-service 的 {@code /internal/ai/tickets/**}（网关不路由该前缀），
 * 每次请求显式携带 {@code X-Internal-Token} 共享密钥。失败时 Feign 抛出异常，由
 * SupportTicketAiService 按「索引降级不阻断业务、草稿失败明确提示、不伪造草稿」原则处理。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
@FeignClient(name = "ai-service", contextId = "supportAiTicketClient")
public interface SupportAiTicketClient {

    /**
     * 幂等同步单条工单向量索引。
     */
    @PostMapping("/internal/ai/tickets/index")
    ApiResponse<AiTicketIndexResult> index(@RequestHeader("X-Internal-Token") String internalToken,
                                           @RequestBody AiTicketIndexCommand command);

    /**
     * 召回相似工单向量候选（未做操作者权限过滤）。
     */
    @PostMapping("/internal/ai/tickets/similar")
    ApiResponse<List<AiTicketSimilarHit>> similar(@RequestHeader("X-Internal-Token") String internalToken,
                                                  @RequestBody AiTicketSimilarQuery query);

    /**
     * 生成建议分类与回复草稿（ai-service 内部不做权限与状态判断，由本服务负责）。
     */
    @PostMapping("/internal/ai/tickets/draft")
    ApiResponse<AiTicketDraftResult> draft(@RequestHeader("X-Internal-Token") String internalToken,
                                           @RequestBody AiTicketDraftCommand command);

    /**
     * 批量删除工单向量与登记。
     */
    @PostMapping("/internal/ai/tickets/delete")
    ApiResponse<Integer> delete(@RequestHeader("X-Internal-Token") String internalToken,
                                @RequestBody List<String> ticketIds);
}
