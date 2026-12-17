package com.hbue.ordering.ai.service;

import com.hbue.ordering.ai.mapper.AiPromptTemplateMapper;
import com.hbue.ordering.ai.model.AiPromptTemplateDO;
import com.hbue.ordering.ai.support.AiErrorCode;
import com.hbue.ordering.ai.support.AiScene;
import com.hbue.ordering.common.core.exception.BusinessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Prompt 模板读取服务。
 *
 * <p>每次调用都从数据库读取当前 ACTIVE 的最新版本，不在 JVM 内做长期缓存：Prompt
 * 是低频读取、需要快速生效的配置，直接查询能让运维在数据库切换版本后立即生效，
 * 也避免多实例之间缓存不一致。若以后查询压力成为问题，再加入带版本号的短 TTL
 * 缓存并明确失效策略。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
@Service
public class AiPromptTemplateService {

    /**
     * 日志对象；只记录编码和错误事实，不记录 Prompt 正文。
     */
    private static final Logger log = LoggerFactory.getLogger(AiPromptTemplateService.class);

    /**
     * Prompt 模板数据访问。
     */
    private final AiPromptTemplateMapper mapper;

    /**
     * 创建 Prompt 模板读取服务。
     *
     * @param mapper Prompt 模板数据访问
     */
    public AiPromptTemplateService(AiPromptTemplateMapper mapper) {
        this.mapper = mapper;
    }

    /**
     * 读取场景当前启用的最新 Prompt，不存在或内容为空时按配置缺失失败。
     *
     * @param scene 场景枚举
     * @return 启用中的 Prompt 版本信息
     * @throws BusinessException 没有可用的 ACTIVE 模板时抛出 503 业务异常
     */
    public ActivePrompt requireActive(AiScene scene) {
        AiPromptTemplateDO template = mapper.selectActive(scene.getCode());
        if (template == null || template.getVersion() == null
                || template.getContent() == null || template.getContent().isBlank()) {
            // 只记录编码，不把数据库内容写进日志，避免 Prompt 正文外泄。
            log.error("AI 场景没有可用的启用 Prompt，scene={}", scene.getCode());
            throw new BusinessException(AiErrorCode.PROMPT_MISSING);
        }
        return new ActivePrompt(template.getCode(), template.getVersion(), template.getContent());
    }

    /**
     * 当前启用 Prompt 的不可变快照。
     *
     * @param code     Prompt 编码
     * @param version  版本号
     * @param content  系统提示词正文
     * @author order-system
     * @date 2026-12-17
     */
    public record ActivePrompt(String code, int version, String content) {
    }
}
