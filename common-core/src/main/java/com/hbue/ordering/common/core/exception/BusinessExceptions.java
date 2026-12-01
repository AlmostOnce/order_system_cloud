package com.hbue.ordering.common.core.exception;

/**
 * 业务异常在降级链路中的处理工具。
 *
 * <p>开启 {@code feign.sentinel.enabled} 的服务里，Sentinel 的调用处理器会捕获
 * 所有 {@link Throwable} 并转交 {@code FallbackFactory}，其中包括
 * {@code RemoteErrorDecoder} 从下游 4xx 响应还原出的 {@link BusinessException}。
 * 如果降级工厂不加区分地返回「服务暂不可用」，下游精心给出的业务原因
 * （如「库存不足」「订单不存在」）会被抹掉，前端再次退化为笼统提示。</p>
 *
 * <p>因此每个降级方法在返回兜底响应前，都应先调用本工具方法：
 * 业务异常原样抛出，只有真正的传输或依赖故障才继续走降级。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
public final class BusinessExceptions {

    /**
     * 工具类不允许实例化。
     */
    private BusinessExceptions() {
    }

    /**
     * 失败原因为业务异常时原样抛出。
     *
     * <p>方法正常返回即表示「不是业务异常」，调用方随后按降级逻辑返回兜底响应。
     * 之所以不做返回值，是因为这里表达的是「有条件中断」，而不是「计算结果」。</p>
     *
     * @param cause 降级工厂收到的失败原因
     * @throws BusinessException 当失败原因是业务异常时原样抛出
     */
    public static void rethrowIfBusiness(Throwable cause) {
        if (cause instanceof BusinessException businessException) {
            throw businessException;
        }
    }
}
