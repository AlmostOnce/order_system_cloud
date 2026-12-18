package com.hbue.ordering.ai.dto;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 管理端场景启停请求。
 *
 * <p>只允许切换启用状态，不允许通过该接口新增场景；未知场景编码由服务层按输入
 * 错误拒绝，避免管理端写入与枚举不一致的孤立配置。</p>
 *
 * @author order-system
 * @date 2026-12-18
 */
@Data
public class AiSceneToggleRequest {

    /**
     * true 启用、false 关闭。
     */
    @NotNull(message = "启用状态不能为空")
    private Boolean enabled;
}
