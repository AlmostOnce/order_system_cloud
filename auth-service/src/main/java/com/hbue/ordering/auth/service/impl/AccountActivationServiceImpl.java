package com.hbue.ordering.auth.service.impl;

import com.hbue.ordering.auth.service.AccountActivationService;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.redis.RedisOperationsService;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.user.api.client.AccountActivationClient;
import com.hbue.ordering.user.api.dto.AccountActivationConfirmCommand;
import com.hbue.ordering.user.api.dto.AccountActivationVerifyCommand;
import com.hbue.ordering.user.api.vo.AccountActivationGrantVO;
import feign.FeignException;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.function.Supplier;

/**
 * 邀请账号激活流程的实现。
 *
 * <p>与找回密码保持同一防御口径：按来源 IP 的 SHA-256 摘要限流（校验 30 次/10 分钟、
 * 确认 20 次/10 分钟），认证服务不保存验证码、凭据或密码。远端 4xx 业务拒绝由
 * RemoteErrorDecoder 还原为下游原码与提示；超时、5xx 与响应体损坏统一收敛为 503，
 * 避免网络抖动被误报成「验证码错误」。</p>
 *
 * <p>凭据形态在这里再校验一次（64 位小写十六进制）：下游异常返回畸形值时
 * 直接判为服务不可用，不把不可控字符串交给后续确认步骤。</p>
 *
 * @author order-system
 * @date 2026-12-04
 */
@Service
public class AccountActivationServiceImpl implements AccountActivationService {

    private final AccountActivationClient users;
    private final RedisOperationsService redis;

    public AccountActivationServiceImpl(AccountActivationClient users, RedisOperationsService redis) {
        this.users = users;
        this.redis = redis;
    }

    @Override
    public AccountActivationGrantVO verify(AccountActivationVerifyCommand body, String source) {
        limit("verify", source, 30);
        AccountActivationGrantVO grant = call(() -> users.verify(body));
        if (grant == null || grant.token() == null || !grant.token().matches("[a-f0-9]{64}")) {
            throw unavailable();
        }
        return grant;
    }

    @Override
    public void confirm(AccountActivationConfirmCommand body, String source) {
        limit("confirm", source, 20);
        call(() -> users.confirm(body));
    }

    /**
     * 按来源 IP 限流。
     *
     * <p>键使用来源的 SHA-256 摘要，Redis 中不保存明文 IP；窗口固定 10 分钟，
     * 计数失败时拒绝服务而不是放行。</p>
     *
     * @param action 动作名（verify / confirm）
     * @param source 来源标识
     * @param max    窗口内允许次数
     */
    private void limit(String action, String source, int max) {
        String hash;
        try {
            hash = HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
        Long count = redis.increment(
                "account-activation:ip:" + action + ":" + hash,
                Duration.ofMinutes(10)
        );
        if (count == null || count > max) {
            throw new BusinessException(CommonErrorCode.TOO_MANY_REQUESTS, "操作过于频繁，请稍后再试");
        }
    }

    /**
     * 调用用户服务并统一翻译失败。
     *
     * @param operation 远端调用
     * @param <T>       返回类型
     * @return 业务数据
     */
    private <T> T call(Supplier<ApiResponse<T>> operation) {
        try {
            ApiResponse<T> response = operation.get();
            if (response == null) {
                throw unavailable();
            }
            // 统一响应包以 200 返回但业务码非成功，属于下游显式拒绝，按原码翻译后抛出。
            if (!CommonErrorCode.SUCCESS.code().equals(response.getCode())) {
                throw failure(response.getCode(), response.getMessage());
            }
            return response.getData();
        } catch (FeignException error) {
            // 4xx 已由 RemoteErrorDecoder 还原；这里只剩超时、5xx 与响应体损坏。
            throw unavailable();
        }
    }

    private BusinessException failure(String code, String message) {
        for (CommonErrorCode error : CommonErrorCode.values()) {
            if (error.code().equals(code)) {
                return new BusinessException(
                        error,
                        message == null || message.isBlank()
                                ? "激活失败，请重新打开开通链接或联系管理员" : message
                );
            }
        }
        return unavailable();
    }

    private BusinessException unavailable() {
        return new BusinessException(CommonErrorCode.SERVICE_UNAVAILABLE, "账号激活服务暂不可用，请稍后再试");
    }
}
