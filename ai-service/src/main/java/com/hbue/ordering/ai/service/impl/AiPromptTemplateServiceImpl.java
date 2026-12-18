package com.hbue.ordering.ai.service.impl;

import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.hbue.ordering.ai.mapper.AiPromptTemplateMapper;
import com.hbue.ordering.ai.model.AiPromptTemplateDO;
import com.hbue.ordering.ai.service.AiPromptTemplateService;
import com.hbue.ordering.ai.support.AiErrorCode;
import com.hbue.ordering.ai.support.AiScene;
import com.hbue.ordering.common.core.exception.BusinessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Prompt 模板读取实现。
 *
 * <p>读取规则固定为「场景编码 + status=ACTIVE + version 最大」；查询由 Mapper 完成，
 * 本类只做空值与正文校验。取不到时抛出配置缺失错误码，调用方据此决定隐藏入口或走
 * 非 AI 路径，不会带着空系统指令调用模型。</p>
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
     * Prompt 模板数据访问。
     */
    private final AiPromptTemplateMapper mapper;

    /**
     * 创建 Prompt 模板读取实现。
     *
     * @param mapper Prompt 模板数据访问
     */
    public AiPromptTemplateServiceImpl(AiPromptTemplateMapper mapper) {
        this.mapper = mapper;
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
        AiPromptTemplateDO template = mapper.selectActive(scene.getCode());
        if (template == null || template.getVersion() == null
                || template.getContent() == null || template.getContent().isBlank()) {
            // 只记录编码，不把数据库内容写进日志，避免 Prompt 正文外泄。
            log.error("AI 场景没有可用的启用 Prompt，scene={}", scene.getCode());
            throw new BusinessException(AiErrorCode.PROMPT_MISSING);
        }
        return new ActivePrompt(template.getCode(), template.getVersion(), template.getContent());
    }
}
