package com.hbue.ordering.ai.service;

import com.hbue.ordering.common.core.exception.BusinessException;

import java.time.LocalDate;

/**
 * AI token 配额服务（场景维度 + 原子预留）。
 *
 * <p><b>记账方式</b>：调用模型前按配置的预估值一次性预留 token，预留同时累加到三个
 * Redis 计数——「用户 + 场景」「用户总量」「全局总量」，任一计数超出上限即整体拒绝；
 * 模型返回后按实际用量校正，调用失败则释放全部预留。相比「先读后写」的预检方式，
 * 并发窗口内最多越界「实际用量 - 预估值」的单次差额，不会被并发请求放大。</p>
 *
 * <p><b>失败语义</b>：预留阶段 Redis 不可用时按失败关闭处理
 * （{@code AI_503_04}），不能确认成本上限就不放行模型调用；预留后的校正失败只记
 * 错误日志，不把已经完成的模型调用伪造成失败，也不诱导用户重试。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
public interface AiQuotaService {

    /**
     * 在调用模型前原子预留一次请求的估算 token（场景每日上限使用全局默认）。
     *
     * <p>保留给没有场景配置覆盖的内部调用；等价于传入 {@code null} 的场景上限。</p>
     *
     * @param userId    内部用户编号
     * @param sceneCode 场景编码；为空按 unknown 记录，不影响计数
     * @return 预留凭据，调用方必须在成功结算或失败时释放
     * @throws BusinessException 场景/用户/全局额度不足，或配额存储不可用时抛出
     */
    default QuotaReservation reserve(long userId, String sceneCode) {
        return reserve(userId, sceneCode, null);
    }

    /**
     * 在调用模型前原子预留一次请求的估算 token，可指定场景每日上限。
     *
     * <p>场景上限来自 {@code ai_scene_config.scene_daily_tokens}；为空表示沿用
     * {@code ai.quota.scene-daily-tokens}。用户总量与全局总量仍按全局配置判断。</p>
     *
     * @param userId           内部用户编号
     * @param sceneCode        场景编码；为空按 unknown 记录，不影响计数
     * @param sceneDailyTokens 场景每日上限覆盖值，可为空
     * @return 预留凭据，调用方必须在成功结算或失败时释放
     * @throws BusinessException 场景/用户/全局额度不足，或配额存储不可用时抛出
     */
    QuotaReservation reserve(long userId, String sceneCode, Long sceneDailyTokens);

    /**
     * 模型返回后按实际用量校正预留。
     *
     * <p>校正差额可能为负（实际少于预留），实现按存在性逐个调整；校正失败只记日志，
     * 不覆盖模型结果。</p>
     *
     * @param reservation  预留凭据；为空时直接返回
     * @param actualTokens 模型返回的实际 token 合计；负数按 0 处理
     */
    void settle(QuotaReservation reservation, long actualTokens);

    /**
     * 释放预留（模型调用失败或流程提前终止时使用）。
     *
     * <p>失败调用没有可信的 Usage，按「不计费」处理：释放后用户额度恢复到调用前。
     * 平台预算可能因此低估少量真实成本，但不会让用户为重试失败买单。</p>
     *
     * @param reservation 预留凭据；为空时直接返回
     */
    void release(QuotaReservation reservation);

    /**
     * 一次模型调用的配额预留凭据。
     *
     * <p>记录范围、自然日与预留量：校正与释放都以预留时的自然日为准，保证跨天请求
     * 不会把用量记到错误的日期。凭据本身不包含用户输入或模型输出。</p>
     *
     * @param userId         内部用户编号
     * @param sceneCode      场景编码
     * @param date           预留所属自然日
     * @param reservedTokens 预留的 token 数
     */
    record QuotaReservation(long userId, String sceneCode, LocalDate date, long reservedTokens) {
    }
}
