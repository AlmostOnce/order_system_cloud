package com.hbue.ordering.ai.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 管理端新建 Prompt 版本请求。
 *
 * <p>新版本固定以 DRAFT 状态写入，不会立即影响线上回答；由管理员再调用启用接口
 * 才会切换。场景编码只接受已登记枚举，正文限长防止把超大文本写入配置表。</p>
 *
 * @author order-system
 * @date 2026-12-18
 */
@Data
public class AiPromptCreateRequest {

    /**
     * 场景编码，例如 assistant。
     */
    @NotBlank(message = "场景编码不能为空")
    @Size(max = 32, message = "场景编码最长 32 个字符")
    private String sceneCode;

    /**
     * 系统提示词正文。
     */
    @NotBlank(message = "Prompt 正文不能为空")
    @Size(max = 8000, message = "Prompt 正文最长 8000 个字符")
    private String content;

    /**
     * 版本说明，便于追溯为什么调整。
     */
    @Size(max = 255, message = "版本说明最长 255 个字符")
    private String remark;
}
