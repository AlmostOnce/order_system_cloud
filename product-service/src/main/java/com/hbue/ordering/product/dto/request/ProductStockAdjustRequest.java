package com.hbue.ordering.product.dto.request;

import com.hbue.ordering.stock.api.dto.StockAdjustMode;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 管理端调整菜品库存请求。
 *
 * <p>仅由店主在档口菜单管理页提交；操作者由服务端从登录 JWT 提取，不接收前端传入的
 * operatorId。{@code requestId} 用于跨网络重试时幂等：同一操作重复提交不会重复调整库存。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
@Data
public class ProductStockAdjustRequest {

    /**
     * 调整语义：SET 设为指定可售数，DELTA 在当前可售数上增减。
     */
    @NotNull(message = "调整方式不能为空")
    private StockAdjustMode mode;

    /**
     * 调整数量：SET 时必须大于等于 0；DELTA 允许为负，但最终可售数量不得小于 0。
     */
    @NotNull(message = "调整数量不能为空")
    @Min(value = -1000000, message = "调整数量超出允许范围")
    @Max(value = 1000000, message = "调整数量超出允许范围")
    private Integer quantity;

    /**
     * 调整原因，最多 255 个字符，写入库存流水备注。
     */
    @Size(max = 255, message = "调整原因最多 255 个字符")
    private String reason;

    /**
     * 幂等键，前端每次用户操作生成一次；同一库存行相同键只生效一次。
     */
    @NotBlank(message = "幂等键不能为空")
    @Size(max = 64, message = "幂等键最多 64 个字符")
    private String requestId;
}
