package com.hbue.ordering.user.client.vo;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * AI 服务返回的账号注销清理结果。
 *
 * @author order-system
 * @date 2026-12-25
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class AiAccountCleanupResultVO {

    /** 本次删除的长期记忆台账行数（对应 Milvus 向量已同步删除）。 */
    private int memoryRows;

    /** 是否已完成 L2 用户画像行删除。 */
    private boolean profileCleaned;
}
