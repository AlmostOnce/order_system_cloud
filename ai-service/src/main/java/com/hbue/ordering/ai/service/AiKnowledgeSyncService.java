package com.hbue.ordering.ai.service;

/**
 * 知识文档原件拉取与索引编排。
 *
 * <p>本服务负责把「台账里的一篇文档」变成「文件服务原件流 + 索引服务重建」：管理端
 * 手动重建与定时对账共用同一入口，避免两处各自拼装文件键、超时和异常处理。索引
 * 服务内部的租约、版本校验与失败状态仍由索引实现负责，本服务不重复实现。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
public interface AiKnowledgeSyncService {

    /**
     * 拉取指定文档的原件并重建向量。
     *
     * @param documentId 文档编号
     * @return 成功写入的块数
     * @throws com.hbue.ordering.common.core.exception.BusinessException 文档不存在、已停用、
     *         索引冲突、原件拉取失败或解析失败时抛出
     */
    int rebuild(long documentId);

    /**
     * 扫描待处理、失败未超限以及模型/结构已变化的文档并逐篇重建。
     *
     * <p>由定时任务调用，调用方需先取得全局调度租约。单篇失败只累加失败计数，不影响
     * 同批其它文档；具体原因写入台账的 {@code lastError}。</p>
     *
     * @return 本轮处理结果统计
     */
    SyncResult syncPending();

    /**
     * 一轮扫描的处理结果。
     *
     * @param attempted 本轮处理的文档数
     * @param succeeded 重建成功的文档数
     * @param failed 重建失败的文档数
     * @param chunks 成功写入的向量块总数
     */
    record SyncResult(int attempted, int succeeded, int failed, int chunks) {
    }
}
