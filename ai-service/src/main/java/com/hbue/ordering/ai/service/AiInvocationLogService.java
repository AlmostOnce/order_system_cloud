package com.hbue.ordering.ai.service;

import com.hbue.ordering.ai.model.AiTokenUsage;

/**
 * 模型调用审计写入服务。
 *
 * <p>审计写入采用尽力而为（best effort）策略：成功或失败都写一条，写入数据库失败
 * 只记错误日志，不覆盖原始业务异常，也不阻断已经得到或已经失败的模型调用。原因是
 * 审计是旁路事实，而不是业务判据；若审计库故障让用户看不到模型已经生成的回答，
 * 会放大故障面。缺失的审计应通过日志告警发现并补偿，不能静默。</p>
 *
 * <p>日志只记录内部用户编号、场景、提供方、模型、token 和错误码，不记录用户原始
 * 输入、Prompt 正文或模型回答，避免把对话隐私写进成本审计表。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
public interface AiInvocationLogService {

    /**
     * 记录一次成功的模型调用。
     *
     * @param userId        内部用户编号
     * @param sceneCode     场景编码
     * @param provider      模型提供方
     * @param model         实际模型名
     * @param promptVersion 使用的 Prompt 版本；内部维护类调用没有版本化 Prompt 时传空
     * @param usage         token 用量
     * @param durationMs    调用耗时（毫秒）
     */
    void recordSuccess(long userId, String sceneCode, String provider, String model,
                       Integer promptVersion, AiTokenUsage usage, long durationMs);

    /**
     * 记录一次失败的模型调用。
     *
     * @param userId        内部用户编号
     * @param sceneCode     场景编码
     * @param provider      模型提供方
     * @param model         模型名
     * @param promptVersion Prompt 版本；调用前解析失败时为空
     * @param errorCode     业务错误码
     * @param durationMs    调用耗时（毫秒）
     */
    void recordFailure(long userId, String sceneCode, String provider, String model,
                       Integer promptVersion, String errorCode, long durationMs);
}
