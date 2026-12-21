package com.hbue.ordering.ai.service.impl;

import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.hbue.ordering.ai.config.AiProperties;
import com.hbue.ordering.ai.mapper.AiPromptTemplateMapper;
import com.hbue.ordering.ai.model.AiPromptTemplateDO;
import com.hbue.ordering.ai.service.AiPromptTemplateService;
import com.hbue.ordering.ai.support.AiErrorCode;
import com.hbue.ordering.ai.support.AiScene;
import com.hbue.ordering.common.core.exception.BusinessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Prompt 模板读取实现（带短 TTL 内存缓存与主动失效）。
 *
 * <p>读取规则固定为「场景编码 + status=ACTIVE + version 最大」。为避免高频对话
 * 每次都查数据库，这里对命中的 ACTIVE 快照做短 TTL（默认 30 秒，0 表示关闭）内存缓存；
 * 管理端在事务提交后调用 {@link #evict(String)} 主动失效本机缓存，多实例之间最多在
 * TTL 窗口内收敛。缺失配置不缓存，确保补齐种子数据后下一次请求立刻恢复。</p>
 *
 * <p>继承 {@link ServiceImpl} 复用 MyBatis-Plus 的单表基础能力；原有字段、构造器与领域方法
 * 保持不变，调用边界仍以本类的领域方法为准。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
@Service
public class AiPromptTemplateServiceImpl
        extends ServiceImpl<AiPromptTemplateMapper, AiPromptTemplateDO>
        implements AiPromptTemplateService {

    /**
     * 日志对象；只记录编码和错误事实，不记录 Prompt 正文。
     */
    private static final Logger log = LoggerFactory.getLogger(AiPromptTemplateServiceImpl.class);

    /**
     * 默认缓存时长（秒），仅在未传入 {@link AiProperties} 的单测构造中使用。
     */
    private static final int DEFAULT_CACHE_TTL_SECONDS = 30;

    /**
     * Prompt 模板数据访问。
     */
    private final AiPromptTemplateMapper mapper;

    /**
     * 缓存过期时长（纳秒）；为 0 时禁用缓存、每次直查数据库。
     */
    private final long cacheTtlNanos;

    /**
     * 单调时钟源，便于单元测试精确验证 TTL 过期而无需线程休眠。
     */
    private final LongSupplier nanoClock;

    /**
     * 场景编码 → 当前启用 Prompt 快照缓存。
     */
    private final Map<String, CacheEntry> cache = new ConcurrentHashMap<>();

    /**
     * Spring 装配构造器。
     *
     * @param mapper     Prompt 模板数据访问
     * @param properties 业务参数配置（提供 {@code promptCacheTtlSeconds}）
     */
    @Autowired
    public AiPromptTemplateServiceImpl(AiPromptTemplateMapper mapper, AiProperties properties) {
        this(mapper,
                properties == null ? DEFAULT_CACHE_TTL_SECONDS : properties.getPromptCacheTtlSeconds(),
                System::nanoTime);
    }

    /**
     * 兼容构造器，供未传入配置对象的单元测试使用，默认 TTL 30 秒。
     *
     * @param mapper Prompt 模板数据访问
     */
    public AiPromptTemplateServiceImpl(AiPromptTemplateMapper mapper) {
        this(mapper, DEFAULT_CACHE_TTL_SECONDS, System::nanoTime);
    }

    /**
     * 可注入时钟与 TTL 的构造器，供缓存过期与失效单元测试使用。
     *
     * @param mapper          Prompt 模板数据访问
     * @param cacheTtlSeconds 缓存时长（秒），0 表示禁用缓存
     * @param nanoClock       单调时钟源
     */
    AiPromptTemplateServiceImpl(AiPromptTemplateMapper mapper, int cacheTtlSeconds, LongSupplier nanoClock) {
        this.mapper = mapper;
        this.cacheTtlNanos = Math.max(cacheTtlSeconds, 0) > 0
                ? TimeUnit.SECONDS.toNanos(cacheTtlSeconds) : 0L;
        this.nanoClock = nanoClock == null ? System::nanoTime : nanoClock;
    }

    /**
     * 读取场景当前启用的最新 Prompt，不存在或内容为空时按配置缺失失败。
     *
     * @param scene 场景枚举
     * @return 启用中的 Prompt 版本信息
     * @throws BusinessException 没有可用的 ACTIVE 模板时抛出 503 业务异常
     */
    @Override
    public ActivePrompt requireActive(AiScene scene) {
        String sceneCode = scene.getCode();
        if (cacheTtlNanos > 0L) {
            CacheEntry entry = cache.get(sceneCode);
            if (entry != null && entry.expireAtNanos() > nanoClock.getAsLong()) {
                return entry.prompt();
            }
        }
        AiPromptTemplateDO template = mapper.selectActive(sceneCode);
        if (template == null || template.getVersion() == null
                || template.getContent() == null || template.getContent().isBlank()) {
            // 缺失配置不写入缓存，便于运维补齐数据后立即生效；日志只记录编码不写正文。
            cache.remove(sceneCode);
            log.error("AI 场景没有可用的启用 Prompt，scene={}", sceneCode);
            throw new BusinessException(AiErrorCode.PROMPT_MISSING);
        }
        ActivePrompt active = new ActivePrompt(template.getCode(), template.getVersion(), template.getContent());
        if (cacheTtlNanos > 0L) {
            cache.put(sceneCode, new CacheEntry(active, nanoClock.getAsLong() + cacheTtlNanos));
        }
        return active;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void evict(String sceneCode) {
        if (sceneCode == null || sceneCode.isBlank()) {
            return;
        }
        cache.remove(sceneCode);
    }

    /**
     * 缓存条目：不可变 Prompt 快照 + 单调时钟到期时间。
     *
     * @param prompt        启用中的 Prompt 快照
     * @param expireAtNanos 单调时钟到期时间戳
     */
    private record CacheEntry(ActivePrompt prompt, long expireAtNanos) {
    }
}
