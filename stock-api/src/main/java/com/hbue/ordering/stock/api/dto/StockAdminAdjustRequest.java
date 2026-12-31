package com.hbue.ordering.stock.api.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 管理端调整库存内部请求。
 *
 * <p>由 product-service 在完成角色与窗口数据范围校验后调用 stock-service：
 * 请求必须携带稳定的 {@code requestId} 作为 {@code stock_flow.biz_ref} 幂等键，
 * 重复提交同一 {@code requestId} 只返回首次调整结果，不重复写流水。
 * {@code operatorId} 由上游从登录 JWT 提取，库存服务不信任客户端传入的操作者信息。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StockAdminAdjustRequest {

    /**
     * 调整语义：SET 设为指定数量，DELTA 在当前数量上增减。
     */
    @NotNull(message = "调整方式不能为空")
    private StockAdjustMode mode;

    /**
     * 调整数量：SET 时必须大于等于 0；DELTA 时允许为负，最终可售数量不得小于 0。
     */
    @NotNull(message = "调整数量不能为空")
    @Min(value = -1000000, message = "调整数量超出允许范围")
    @Max(value = 1000000, message = "调整数量超出允许范围")
    private Integer quantity;

    /**
     * 调整原因，写入库存流水备注，最多 255 个字符。
     */
    @Size(max = 255, message = "调整原因最多 255 个字符")
    private String reason;

    /**
     * 幂等键，由调用方每次用户操作生成一次；同一库存行上重复使用同一键只生效一次。
     */
    @NotBlank(message = "幂等键不能为空")
    @Size(max = 64, message = "幂等键最多 64 个字符")
    private String requestId;

    /**
     * 操作者 user_id，写入库存流水用于追溯。
     */
    @NotNull(message = "操作者不能为空")
    @Positive(message = "操作者 ID 必须为正整数")
    private Long operatorId;
}
