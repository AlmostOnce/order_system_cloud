package com.hbue.ordering.ai.service.impl;

import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.hbue.ordering.ai.mapper.AiInvocationLogMapper;
import com.hbue.ordering.ai.model.AiInvocationLogDO;
import com.hbue.ordering.ai.model.AiTokenUsage;
import com.hbue.ordering.ai.service.AiInvocationLogService;
import com.hbue.ordering.common.web.trace.RequestIdFilter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

/**
 * 模型调用审计写入实现。
 *
 * <p>成功与失败共用同一套公共字段装配；写入异常统一吞掉并记录 error 日志。审计行
 * 只保留成本与排障需要的结构化字段，不复制 Prompt 正文、用户输入或模型回答。</p>
 *
 * <p>按数据库列宽截断字符串，避免超长模型名或请求标识导致整条审计写入失败。</p>
 *
 * <p>继承 {@link ServiceImpl} 复用 MyBatis-Plus 的单表基础能力；原有字段、构造器与领域方法
 * 保持不变，调用边界仍以本类的领域方法为准。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
@Service
public class AiInvocationLogServiceImpl
        extends ServiceImpl<AiInvocationLogMapper, AiInvocationLogDO>
        implements AiInvocationLogService {

    /**
     * 调用成功状态值。
     */
    private static final String STATUS_SUCCESS = "SUCCESS";

    /**
     * 调用失败状态值。
     */
    private static final String STATUS_FAILED = "FAILED";

    /**
     * 链路追踪标识在 MDC 中的键名；当前项目未统一写入时可为空。
     */
    private static final String TRACE_ID_MDC_KEY = "traceId";

    /**
     * 日志对象。
     */
    private static final Logger log = LoggerFactory.getLogger(AiInvocationLogServiceImpl.class);

    /**
     * 调用审计数据访问。
     */
    private final AiInvocationLogMapper mapper;

    /**
     * 创建调用审计写入实现。
     *
     * @param mapper 调用审计数据访问
     */
    public AiInvocationLogServiceImpl(AiInvocationLogMapper mapper) {
        this.mapper = mapper;
    }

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
     * @return 成功落库后回填的调用审计主键；写入失败时返回 null（不阻断对话）
     */
    @Override
    public Long recordSuccess(long userId, String sceneCode, String provider, String model,
                              Integer promptVersion, AiTokenUsage usage, long durationMs) {
        AiInvocationLogDO row = baseRow(userId, sceneCode, provider, model, durationMs);
        row.setPromptVersion(promptVersion);
        AiTokenUsage actualUsage = usage == null ? AiTokenUsage.ZERO : usage;
        row.setInputTokens(actualUsage.inputTokens());
        row.setOutputTokens(actualUsage.outputTokens());
        row.setTotalTokens(actualUsage.totalTokens());
        row.setStatus(STATUS_SUCCESS);
        return write(row);
    }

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
    @Override
    public void recordFailure(long userId, String sceneCode, String provider, String model,
                              Integer promptVersion, String errorCode, long durationMs) {
        AiInvocationLogDO row = baseRow(userId, sceneCode, provider, model, durationMs);
        row.setPromptVersion(promptVersion);
        row.setStatus(STATUS_FAILED);
        row.setErrorCode(errorCode);
        write(row);
    }

    /**
     * 构造成功与失败共有的审计字段。
     *
     * @param userId     内部用户编号
     * @param sceneCode  场景编码
     * @param provider   模型提供方
     * @param model      模型名
     * @param durationMs 调用耗时（毫秒）
     * @return 填充了公共字段的审计行
     */
    private AiInvocationLogDO baseRow(long userId, String sceneCode, String provider,
                                      String model, long durationMs) {
        AiInvocationLogDO row = new AiInvocationLogDO();
        row.setUserId(userId);
        row.setRequestId(truncate(MDC.get(RequestIdFilter.MDC_KEY), 64));
        row.setTraceId(truncate(MDC.get(TRACE_ID_MDC_KEY), 64));
        row.setSceneCode(truncate(sceneCode, 64));
        row.setProvider(truncate(provider, 32));
        row.setModel(truncate(model, 128));
        row.setDurationMs(Math.max(durationMs, 0L));
        return row;
    }

    /**
     * 把审计行写入数据库；任何写入异常都被吞掉并记录错误日志。
     *
     * @param row 待写入的审计行
     * @return 插入成功时回填的自增主键；失败时返回 null
     */
    private Long write(AiInvocationLogDO row) {
        try {
            mapper.insertRow(row);
            return row.getId();
        } catch (RuntimeException exception) {
            log.error("写入 AI 调用审计失败，scene={}, provider={}, model={}",
                    row.getSceneCode(), row.getProvider(), row.getModel(), exception);
            return null;
        }
    }

    /**
     * 按数据库列宽截断字符串，避免超长模型名等导致审计写入失败。
     *
     * @param value   原始值，可空
     * @param maxLen  最大字符长度
     * @return 截断后的值；原始值为空时返回 null
     */
    private String truncate(String value, int maxLen) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.length() <= maxLen ? value : value.substring(0, maxLen);
    }
}
