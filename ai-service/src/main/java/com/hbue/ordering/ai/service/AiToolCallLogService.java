package com.hbue.ordering.ai.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.hbue.ordering.ai.model.AiToolCallLogDO;

/**
 * AI 只读工具调用审计服务。
 *
 * <p>工具执行方在每次调用结束时登记工具名、参数摘要、耗时与结果状态；
 * 写入失败只记日志，不影响本轮对话回答。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
public interface AiToolCallLogService extends IService<AiToolCallLogDO> {

    /**
     * 记录一次工具调用结果。
     *
     * @param userId     调用者内部用户编号
     * @param sceneCode  AI 场景编码
     * @param toolName   工具名
     * @param argsDigest 参数摘要（已截断，不含下游响应）
     * @param durationMs 耗时（毫秒）
     * @param status     结果状态：SUCCESS / FAILED
     * @param errorCode  失败错误码，成功传空字符串
     */
    void record(long userId, String sceneCode, String toolName, String argsDigest,
                long durationMs, String status, String errorCode);
}
