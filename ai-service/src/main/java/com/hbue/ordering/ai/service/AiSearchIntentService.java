package com.hbue.ordering.ai.service;

import com.hbue.ordering.ai.dto.AiSearchIntentResponse;
import com.hbue.ordering.product.api.dto.SearchContextTurn;

import java.util.List;

/**
 * 搜索查询理解服务。
 *
 * <p>把一句自然语言查询（以及可选的多轮上下文）解析成结构化检索意图，供搜索服务在关键词检索之外
 * 追加价格区间、口味标签与范围条件。服务只做「理解」，不回答问题、不检索知识库、不写会话。</p>
 *
 * <p>失败语义：场景关闭、Prompt 缺失、配额不足、并发超限、模型不可用或输出无法解析时
 * 抛出业务异常，由调用方回退到关键词检索或历史槽位降级合并。本服务不吞异常，也不伪造空意图。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
public interface AiSearchIntentService {

    /**
     * 单轮解析查询意图（无上下文）。
     *
     * @param userId 内部用户编号，用于配额、并发与审计
     * @param query  用户原始查询
     * @return 结构化检索意图
     */
    default AiSearchIntentResponse understand(long userId, String query) {
        return understand(userId, query, List.of());
    }

    /**
     * 解析查询意图，支持多轮追问改写与槽位合并。
     *
     * @param userId  内部用户编号，用于配额、并发与审计
     * @param query   用户本轮原始查询
     * @param context 最近若干轮搜索历史，可为空；非空时模型合并后还会经服务端确定性槽位合并兜底
     * @return 结构化检索意图及可选的上下文改写句
     * @throws com.hbue.ordering.common.core.exception.BusinessException
     *         输入非法、场景未开启、配额不足、并发超限、模型不可用或输出不可解析时抛出
     */
    AiSearchIntentResponse understand(long userId, String query, List<SearchContextTurn> context);
}
