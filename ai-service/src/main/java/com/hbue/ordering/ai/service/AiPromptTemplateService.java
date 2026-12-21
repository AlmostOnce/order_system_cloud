package com.hbue.ordering.ai.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.hbue.ordering.ai.model.AiPromptTemplateDO;
import com.hbue.ordering.ai.support.AiScene;
import com.hbue.ordering.common.core.exception.BusinessException;

/**
 * Prompt 模板读取服务。
 *
 * <p>每次调用读取场景当前启用的最新版本，不在 JVM 内做长期缓存：Prompt 是低频读取、
 * 需要快速生效的配置，直接查询能让运维在数据库切换版本后立即生效，也避免多实例之间
 * 缓存不一致。若以后查询压力成为问题，再引入带版本号的短 TTL 缓存并明确失效策略。</p>
 *
 * <p>取不到 ACTIVE 模板时按配置缺失失败，不发起模型调用；错误只记录场景编码，
 * 不把 Prompt 正文写入日志。</p>
 *
 * <p>接口继承 {@link IService} 复用 MyBatis-Plus 的基础单表能力；业务规则仍由下列领域方法保证，
 * 调用方不要用通用 CRUD 绕过状态与权限判断。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
public interface AiPromptTemplateService extends IService<AiPromptTemplateDO> {

    /**
     * 读取场景当前启用的最新 Prompt，不存在或内容为空时按配置缺失失败。
     *
     * @param scene 场景枚举
     * @return 启用中的 Prompt 版本信息
     * @throws BusinessException 没有可用的 ACTIVE 模板时抛出 503 业务异常
     */
    ActivePrompt requireActive(AiScene scene);

    /**
     * 主动失效指定场景的 Prompt 缓存（管理端启用新版本后调用）。
     *
     * <p>提供默认空实现，避免无缓存的替身或历史实现必须重写该方法。</p>
     *
     * @param sceneCode 场景编码
     */
    default void evict(String sceneCode) {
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
    record ActivePrompt(String code, int version, String content) {
    }
}
