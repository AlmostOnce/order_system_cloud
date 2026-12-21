package com.hbue.ordering.ai.service.impl;

import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.hbue.ordering.ai.mapper.AiToolCallLogMapper;
import com.hbue.ordering.ai.model.AiToolCallLogDO;
import com.hbue.ordering.ai.service.AiToolCallLogService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * AI 只读工具调用审计服务实现。
 *
 * <p>审计是旁路能力：写入异常只记录告警日志，不向工具调用方抛出，
 * 避免数据库抖动导致本已成功的工具结果变成对话失败。</p>
 *
 * <p>继承 {@link ServiceImpl} 复用 MyBatis-Plus 的单表基础能力；调用边界仍以本类的
 * 领域方法为准。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
@Service
public class AiToolCallLogServiceImpl
        extends ServiceImpl<AiToolCallLogMapper, AiToolCallLogDO>
        implements AiToolCallLogService {

    /**
     * 日志对象。只记录用户、工具名与异常类型，不记录参数与响应正文。
     */
    private static final Logger log = LoggerFactory.getLogger(AiToolCallLogServiceImpl.class);

    /**
     * 工具调用审计数据访问。
     */
    private final AiToolCallLogMapper mapper;

    /**
     * 创建工具调用审计服务。
     *
     * @param mapper 工具调用审计数据访问
     */
    public AiToolCallLogServiceImpl(AiToolCallLogMapper mapper) {
        this.mapper = mapper;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void record(long userId, String sceneCode, String toolName, String argsDigest,
                       long durationMs, String status, String errorCode) {
        AiToolCallLogDO row = new AiToolCallLogDO();
        row.setUserId(userId);
        row.setSceneCode(sceneCode == null ? "" : sceneCode);
        row.setToolName(toolName);
        row.setArgsDigest(argsDigest == null ? "" : argsDigest);
        // 耗时按非负整数入库，数据库列为 INT UNSIGNED，避免负值导致插入失败。
        row.setDurationMs((int) Math.max(0L, Math.min(durationMs, Integer.MAX_VALUE)));
        row.setStatus(status);
        row.setErrorCode(errorCode == null ? "" : errorCode);
        try {
            mapper.insertRow(row);
        } catch (RuntimeException exception) {
            // 审计写入失败不影响工具结果；只记录异常类型，避免把参数摘要再次输出到日志。
            log.warn("AI 工具调用审计写入失败，userId={}，toolName={}，exceptionType={}",
                    userId, toolName, exception.getClass().getSimpleName());
        }
    }
}
