package com.hbue.ordering.ai.dto;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 管理端启用或停用知识文档请求。
 *
 * <p>停用时服务端同步清理向量与登记，启用时置为待索引等待重建。请求不携带版本号：
 * 启停是幂等的状态设置，重复提交同一状态不会产生额外副作用。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
@Data
public class AiKnowledgeDocumentStatusRequest {

    /**
     * true 参与检索，false 停用并清理向量。
     */
    @NotNull(message = "启用状态不能为空")
    private Boolean enabled;
}
