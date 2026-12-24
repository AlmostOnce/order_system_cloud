package com.hbue.ordering.ai.service;

import com.hbue.ordering.ai.dto.AiSearchIntentResponse;

/**
 * 搜索查询理解服务。
 *
 * <p>把一句自然语言查询解析成结构化检索意图，供搜索服务在关键词检索之外追加价格区间、
 * 口味标签与范围条件。服务只做「理解」，不回答问题、不检索知识库、不写会话。</p>
 *
 * <p>失败语义：场景关闭、Prompt 缺失、配额不足、并发超限、模型不可用或输出无法解析时
 * 抛出业务异常，由调用方回退到「原句关键词检索」。本服务不吞异常，也不返回伪造的
 * 空意图，避免把失败伪装成「用户没有表达条件」。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
public interface AiSearchIntentService {

    /**
     * 解析查询意图。
     *
     * @param userId 内部用户编号，用于配额、并发与审计
     * @param query  用户原始查询
     * @return 结构化检索意图
     * @throws com.hbue.ordering.common.core.exception.BusinessException
     *         输入非法、场景未开启、配额不足、并发超限、模型不可用或输出不可解析时抛出
     */
    AiSearchIntentResponse understand(long userId, String query);
}
