package com.hbue.ordering.ai.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * AI 场景配置行，对应 {@code ai_db.ai_scene_config}。
 *
 * <p>一行代表一个场景（如 {@code assistant}）。关闭时请求直接以降级错误结束，不进入
 * 模型调用，便于出故障时用一条 SQL 切回非 AI 路径。模型提供方当前由全局
 * {@code spring.ai.model.chat} 选择，不在场景行里重复配置；等确实需要按场景选不同
 * 模型时，再新增字段并同步模型客户端路由。</p>
 *
 * <p>场景级运行参数（超时、单用户并发、场景每日配额）允许为空：空值表示沿用
 * {@code ai.quota.*} / {@code ai.resilience.*} 的全局默认，管理端留空即可回退默认值。
 * {@link #thinkingEnabled} 当前仅落库与管理端展示，模型层尚未接入。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
@Data
@TableName("ai_scene_config")
public class AiSceneConfigDO {

    /**
     * 数据库自增主键，只用于内部存储。
     */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /**
     * 场景编码，与 {@code AiScene}、Prompt 的 code 保持一致。
     */
    private String sceneCode;

    /**
     * 是否启用：1 启用，0 关闭。使用整数与 TINYINT 对应，读取时由服务层明确比较 1。
     */
    private Integer enabled;

    /**
     * 场景用途说明，便于运营在数据库里识别每一行。
     */
    private String description;

    /**
     * 场景模型调用总超时（毫秒）；为空表示沿用 {@code ai.resilience.total-timeout-ms}。
     */
    private Integer timeoutMs;

    /**
     * 单用户在该场景的在途并发上限；为空表示沿用 {@code ai.quota.user-max-concurrency}。
     */
    private Integer maxUserConcurrency;

    /**
     * 单用户在该场景的每日 token 上限；为空表示沿用 {@code ai.quota.scene-daily-tokens}。
     */
    private Long sceneDailyTokens;

    /**
     * 场景思考模式开关：1 开启，0 关闭；当前仅落库与管理端展示，模型层尚未接入。
     */
    private Integer thinkingEnabled;

    /**
     * 创建时间，由数据库默认值写入。
     */
    private LocalDateTime createdAt;

    /**
     * 最近更新时间，由数据库 ON UPDATE 自动刷新。
     */
    private LocalDateTime updatedAt;

    /**
     * 判断该场景是否启用。
     *
     * @return 仅当 enabled 明确为 1 时返回 true；空值按关闭处理，避免漏配置时放行调用
     */
    public boolean isEnabledFlag() {
        return enabled != null && enabled == 1;
    }

    /**
     * 判断该场景是否开启思考模式。
     *
     * <p>当前仅用于管理端展示与落库，对话链路尚未消费；空值按关闭处理。</p>
     *
     * @return 仅当 thinkingEnabled 明确为 1 时返回 true
     */
    public boolean isThinkingEnabledFlag() {
        return thinkingEnabled != null && thinkingEnabled == 1;
    }
}
