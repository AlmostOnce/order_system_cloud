package com.hbue.ordering.ai.service;

import com.hbue.ordering.common.core.exception.BusinessException;

/**
 * AI 模型调用的并发限流服务（用户级 + 全局级）。
 *
 * <p>本地 Ollama 是单实例推理，并发请求超过实例承载能力后，所有请求的延迟一起上升；
 * 单个用户并发提问也会挤占其他人的容量。配额只限制「总量」，限制不了「同时在跑多少」，
 * 因此需要独立的在途请求槽位。</p>
 *
 * <p><b>失败语义</b>：用户或全局超限时返回 429「繁忙」，不排队等待；Redis 不可用时
 * 返回 503 并按失败关闭处理，不能确认并发上限就不放行模型调用。</p>
 *
 * @author order-system
 * @date 2026-12-18
 */
public interface AiConcurrencyLimiter {

    /**
     * 尝试获取一个在途槽位（用户并发上限使用全局默认）。
     *
     * <p>保留给没有场景配置覆盖的内部调用；等价于传入 {@code null} 的场景并发上限。</p>
     *
     * @param userId 内部用户编号
     * @return 槽位句柄
     * @throws BusinessException 用户或全局并发超限（429），或 Redis 不可用（503）时抛出
     */
    default Slot acquire(long userId) {
        return acquire(userId, null);
    }

    /**
     * 尝试获取一个在途槽位，可指定场景级用户并发上限。
     *
     * <p>用户级与全局级同时占用；任一级超限立即失败，不等待、不排队。返回的槽位必须
     * 在 finally 或 try-with-resources 中关闭，否则只能等槽位到期后自动释放。</p>
     *
     * @param userId             内部用户编号
     * @param userMaxConcurrency 场景级用户并发上限覆盖值；为空或非正数时沿用全局配置
     * @return 槽位句柄
     * @throws BusinessException 用户或全局并发超限（429），或 Redis 不可用（503）时抛出
     */
    Slot acquire(long userId, Integer userMaxConcurrency);

    /**
     * 已获取的在途槽位，支持 try-with-resources。
     *
     * <p>关闭必须幂等：重复调用只释放一次，避免异常路径与 finally 重复执行时产生
     * 多余的 Redis 删除。</p>
     */
    interface Slot extends AutoCloseable {

        /**
         * 释放槽位；重复调用安全。
         */
        @Override
        void close();
    }
}
