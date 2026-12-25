package com.hbue.ordering.support.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 管理端人工修改工单分类请求。
 *
 * <p>仅用于处理人确认分类（包括采纳 AI 建议分类或自行选择其它合法分类）；
 * 服务端按工单当前类型校验分类归属，类型不匹配直接返回 400。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
@Data
public class SupportCategoryUpdateRequest {

    /** 目标分类编码，必须在 SupportCategory 白名单且与工单类型匹配。 */
    @NotBlank(message = "分类不能为空")
    @Size(max = 32, message = "分类编码最长 32 字符")
    private String category;
}
