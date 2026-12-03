package com.hbue.ordering.auth.service;

import com.hbue.ordering.auth.model.DeviceInfo;
import com.hbue.ordering.auth.model.RefreshTokenInfo;
import com.hbue.ordering.auth.vo.ActiveSessionVO;

import java.util.List;

/**
 * Refresh Token 服务。
 *
 * <p>负责生成、读取、消费和删除 Redis 中保存的 Refresh Token。Token 本身为
 * 随机凭据，用户身份信息保存在服务端；刷新时必须先验证并消费旧 Token，不能
 * 仅凭客户端传入的字符串直接签发新访问令牌。</p>
 *
 * @author order-system
 * @date 2026-09-22
 */
public interface RefreshTokenService {

    /**
     * 创建并保存 Refresh Token。
     *
     * @param userId   用户 ID
     * @param username 用户名
     * @param roleCode 角色编码
     * @return Refresh Token
     * @throws RuntimeException Redis 写入或设置过期时间失败时抛出
     */
    String createRefreshToken(
            Long userId,
            String username,
            String roleCode
    );

    String createRefreshToken(Long userId, String username, String roleCode, long credentialVersion);

    /**
     * 创建并保存 Refresh Token，并沿用会话链的首次签发时间。
     *
     * <p>轮换时必须传入旧令牌的首次签发时间，使新令牌的过期时间取"单次有效期"与
     * "绝对会话剩余时间"的较小值，刷新无法延长会话总寿命。</p>
     *
     * @param userId            用户 ID
     * @param username          用户名
     * @param roleCode          角色编码
     * @param credentialVersion 凭据版本
     * @param issuedAtMillis    会话首次签发时间（epoch 毫秒）；登录时传当前时间
     * @return Refresh Token
     * @throws com.hbue.ordering.common.core.exception.BusinessException 会话已超过绝对有效期时抛出
     * @throws IllegalStateException Redis 写入或设置过期时间失败时抛出
     */
    String createRefreshToken(Long userId, String username, String roleCode, long credentialVersion,
                              long issuedAtMillis);

    /**
     * 根据 Refresh Token 获取用户信息。
     *
     * @param refreshToken Refresh Token
     * @return 用户信息；Token 不存在或已过期时返回 null
     * @throws RuntimeException Redis 查询失败时抛出
     */
    RefreshTokenInfo getRefreshTokenInfo(String refreshToken);

    /**
     * 用会话设备信息创建 Refresh Token。登录入口使用；刷新入口沿用旧令牌的设备信息。
     *
     * @param userId           用户 ID
     * @param username         用户名
     * @param roleCode         角色编码
     * @param credentialVersion 凭据版本
     * @param deviceInfo       登录设备信息
     * @return Refresh Token
     */
    String createRefreshToken(
            Long userId,
            String username,
            String roleCode,
            long credentialVersion,
            DeviceInfo deviceInfo
    );

    /**
     * 创建并保存 Refresh Token，继承旧会话的设备信息与首次签发时间。
     *
     * @param userId           用户 ID
     * @param username         用户名
     * @param roleCode         角色编码
     * @param credentialVersion 凭据版本
     * @param issuedAtMillis   会话链首次签发时间
     * @param sessionId        会话 ID；为空时新生成
     * @param deviceInfo       设备信息
     * @return Refresh Token
     */
    String createRefreshToken(
            Long userId,
            String username,
            String roleCode,
            long credentialVersion,
            long issuedAtMillis,
            String sessionId,
            DeviceInfo deviceInfo
    );

    /**
     * 列出指定用户当前仍可用的会话。
     *
     * <p>只返回展示信息，不返回 Refresh Token。已过期但索引尚未清理的令牌会被跳过。</p>
     *
     * @param userId 用户 ID
     * @return 会话列表，按最近活动倒序
     */
    List<ActiveSessionVO> listSessions(Long userId);

    /**
     * 下线指定用户的一台设备。
     *
     * @param userId    用户 ID，必须与令牌归属一致，防止越权踢他人会话
     * @param sessionId 会话 ID
     * @return 找到并下线时为 true；会话不存在或不属于该用户时为 false
     */
    boolean revokeSession(Long userId, String sessionId);

    /**
     * 删除 Refresh Token。
     *
     * @param refreshToken Refresh Token
     */
    void deleteRefreshToken(String refreshToken);

    /**
     * 原子消费 Refresh Token，确保同一令牌只有一个请求消费成功。
     *
     * @param refreshToken Refresh Token
     * @return Redis 确认删除令牌时返回 true；令牌已被消费时返回 false
     * @throws com.hbue.ordering.common.core.exception.BusinessException Redis 无法明确确认消费结果时抛出
     */
    boolean consumeRefreshToken(String refreshToken);

    /**
     * 获取 Refresh Token 有效期。
     *
     * @return 有效期，单位为秒
     */
    long getRefreshTokenTtlSeconds();

    /**
     * 获取同一会话链允许存活的最长时长。
     *
     * @return 绝对有效期，单位为秒；从首次签发起算，轮换不延长
     */
    long getRefreshTokenMaxLifetimeSeconds();
}
