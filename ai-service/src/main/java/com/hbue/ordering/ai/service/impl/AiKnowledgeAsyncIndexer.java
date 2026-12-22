package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.config.AiKnowledgeProperties;
import com.hbue.ordering.ai.service.AiKnowledgeSyncService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

/**
 * 登记成功后的异步索引触发器。
 *
 * <p>登记、替换与重新启用都会把文档置为 PENDING。此前只能依赖定时对账在下一个扫描
 * 周期接手，管理员上传后要等几分钟才看到索引开始。这里在状态写入成功后立刻提交一次
 * 异步重建，让管理端马上能看到进度；定时对账仍然保留，用于进程重启、失败重试以及
 * 模型或结构变化后的补偿，两条路径共用同一套租约，不会重复写入。</p>
 *
 * <p>索引失败不向调用方抛出：异常原因已由索引服务写入台账的 {@code lastError} 与
 * 重试次数，页面按状态展示即可；抛到异步线程里也无人接收。知识库关闭时直接跳过，
 * 避免把“功能未启用”记成文档失败。</p>
 *
 * @author order-system
 * @date 2026-12-22
 */
@Component
public class AiKnowledgeAsyncIndexer {

    private static final Logger LOGGER = LoggerFactory.getLogger(AiKnowledgeAsyncIndexer.class);

    private final AiKnowledgeSyncService syncService;
    private final AiKnowledgeProperties properties;

    /**
     * 创建异步索引触发器。
     *
     * @param syncService 原件拉取与索引编排
     * @param properties 知识库配置，用于判断功能是否启用
     */
    public AiKnowledgeAsyncIndexer(AiKnowledgeSyncService syncService, AiKnowledgeProperties properties) {
        this.syncService = syncService;
        this.properties = properties;
    }

    /**
     * 异步重建指定文档。
     *
     * @param documentId 文档编号
     */
    @Async("aiKnowledgeIndexExecutor")
    public void trigger(long documentId) {
        if (!properties.isEnabled()) {
            // 未启用时既没有向量集合也没有 embedding 依赖，交由管理员启用后再建。
            return;
        }
        try {
            syncService.rebuild(documentId);
        } catch (RuntimeException exception) {
            // 失败状态、失败原因与重试次数由索引服务按版本写入台账，这里只留排查日志。
            LOGGER.warn("知识文档 {} 的异步索引未完成：{}", documentId, exception.getMessage());
        }
    }
}
