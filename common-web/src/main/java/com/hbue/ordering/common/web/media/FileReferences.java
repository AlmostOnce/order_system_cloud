package com.hbue.ordering.common.web.media;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;

import java.util.Locale;

/**
 * 业务仅持久化文件键；展示地址由统一规则派生。
 *
 * <p>文件键固定为 32 位十六进制，既不含路径分隔符也不含协议，因此可以直接作为路径片段
 * 拼进内容地址，不会引入路径穿越或外链跳转。所有接受客户端文件键的入口都应先经过
 * {@link #normalize(String)}，而不是自己写正则。</p>
 *
 * @author order-system
 * @date 2026-10-16
 */
public final class FileReferences {

    /**
     * 工具类不允许实例化。
     */
    private FileReferences() {
    }

    /**
     * 规整并校验文件键。
     *
     * @param key 客户端提交的文件键
     * @return 小写文件键；入参为空时返回 null
     * @throws BusinessException 键不是 32 位十六进制时抛出
     */
    public static String normalize(String key) {
        // 空值表示「未提供」，由调用方决定是保留旧值还是拒绝。
        if (key == null || key.isEmpty()) {
            return null;
        }

        // 只接受 32 位十六进制，挡掉 URL、相对路径与任意字符串。
        if (!key.matches("[a-fA-F0-9]{32}")) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "文件键格式不正确");
        }
        return key.toLowerCase(Locale.ROOT);
    }

    /**
     * 由文件键派生网关下的相对内容地址。
     *
     * @param key 文件键
     * @return 相对内容地址；入参为空时返回 null
     */
    public static String url(String key) {
        String normalized = normalize(key);
        return normalized == null ? null : "/api/files/" + normalized + "/content";
    }
}
