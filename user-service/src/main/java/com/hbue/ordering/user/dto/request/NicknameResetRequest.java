package com.hbue.ordering.user.dto.request;

/**
 * 违规昵称处置请求体（违规昵称处置方案 §5.1）。
 *
 * <p>{@code replacement} 为管理员指定的新昵称；缺省或空白表示使用系统生成的
 * 「原名#16位标记」形态。指定名在服务端走清洗与 2-64 码点校验，豁免黑名单
 * （管理员裁量取代词库，日志留 warning）。</p>
 *
 * @param replacement 管理员指定的新昵称，可为空
 */
public record NicknameResetRequest(String replacement) {
}
