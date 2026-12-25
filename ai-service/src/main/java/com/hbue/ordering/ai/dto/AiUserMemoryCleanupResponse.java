package com.hbue.ordering.ai.dto;

/**
 * 账号注销跨服务清理结果（内部接口响应）。
 *
 * @param memoryRows     本次删除的长期记忆台账行数（对应 Milvus 向量也已同步删除）
 * @param profileCleaned 是否已完成 L2 用户画像行删除
 * @author order-system
 * @date 2026-12-25
 */
public record AiUserMemoryCleanupResponse(int memoryRows, boolean profileCleaned) {
}
