package com.hbue.ordering.common.core.error;

/**
 * 统一错误码契约。
 *
 * <p>通用模块和各业务模块的错误码均通过该接口暴露稳定编码及默认提示，
 * 使异常处理和响应封装不必依赖某一个具体枚举。</p>
 *
 * @author order-system
 * @date 2026-10-14
 */
public interface ErrorCode {

    /**
     * 获取可供接口调用方识别的错误码。
     *
     * @return 稳定的错误码字符串
     */
    String code();

    /**
     * 获取错误码对应的默认中文提示。
     *
     * @return 默认提示信息
     */
    String message();

    /**
     * 获取该错误码应当对应的 HTTP 状态码。
     *
     * <p>统一异常处理器据此决定响应状态，避免在处理器里为每个错误码写一条
     * 字符串相等判断。默认返回 0 表示未声明，由处理器按未实现处理并兜底为 500，
     * 因为「未声明状态」属于实现遗漏，不应伪装成客户端错误。</p>
     *
     * <p>新增错误码时必须显式覆盖本方法，并由单元测试遍历校验，防止遗漏。</p>
     *
     * @return HTTP 状态码；0 表示未声明
     */
    default int httpStatus() {
        return 0;
    }
}
