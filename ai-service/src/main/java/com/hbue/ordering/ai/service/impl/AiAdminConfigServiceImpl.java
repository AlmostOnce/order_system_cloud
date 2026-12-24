package com.hbue.ordering.ai.service.impl;

import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.hbue.ordering.ai.config.AiProperties;
import com.hbue.ordering.ai.dto.AiPromptCreateRequest;
import com.hbue.ordering.ai.dto.AiPromptTemplateVO;
import com.hbue.ordering.ai.dto.AiSceneConfigVO;
import com.hbue.ordering.ai.dto.AiSceneUpdateRequest;
import com.hbue.ordering.ai.mapper.AiPromptTemplateMapper;
import com.hbue.ordering.ai.mapper.AiSceneConfigMapper;
import com.hbue.ordering.ai.model.AiPromptTemplateDO;
import com.hbue.ordering.ai.model.AiSceneConfigDO;
import com.hbue.ordering.ai.service.AiAdminConfigService;
import com.hbue.ordering.ai.service.AiPromptTemplateService;
import com.hbue.ordering.ai.support.AiErrorCode;
import com.hbue.ordering.ai.support.AiPromptTemplateValidator;
import com.hbue.ordering.ai.support.AiScene;
import com.hbue.ordering.common.core.exception.BusinessException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;

/**
 * AI 管理端配置实现。
 *
 * <p><b>版本规则</b>：新建版本号取当前最大值 + 1，状态固定 DRAFT；启用时在同一个
 * 事务中先锁场景配置行，再把同场景 ACTIVE 归档，最后把目标版本置为 ACTIVE。
 * 行锁串行化同场景启用，避免并发操作留下两个 ACTIVE；数据库唯一键
 * {@code (code, version)} 兜底并发创建，冲突转换为 409 而不是 500。</p>
 *
 * <p><b>安全边界</b>：场景编码先经 {@link AiScene#fromCode(String)} 校验，管理端
 * 无法写入枚举之外的孤立配置；Prompt 正文只写入配置表，不进入日志。</p>
 *
 * <p>继承 {@link ServiceImpl} 复用 MyBatis-Plus 的单表基础能力；原有字段、构造器与领域方法
 * 保持不变，调用边界仍以本类的领域方法为准。</p>
 *
 * @author order-system
 * @date 2026-12-18
 */
@Service
public class AiAdminConfigServiceImpl
        extends ServiceImpl<AiSceneConfigMapper, AiSceneConfigDO>
        implements AiAdminConfigService {

    /**
     * 日志对象：只记录场景、版本与操作结果，不记录 Prompt 正文。
     */
    private static final Logger log = LoggerFactory.getLogger(AiAdminConfigServiceImpl.class);

    /**
     * 草稿状态。
     */
    private static final String STATUS_DRAFT = "DRAFT";

    /**
     * 启用状态。
     */
    private static final String STATUS_ACTIVE = "ACTIVE";

    /**
     * 场景配置数据访问。
     */
    private final AiSceneConfigMapper sceneConfigMapper;

    /**
     * Prompt 模板数据访问。
     */
    private final AiPromptTemplateMapper promptTemplateMapper;

    /**
     * Prompt 模板变量白名单校验器。
     */
    private final AiPromptTemplateValidator promptTemplateValidator;

    /**
     * Prompt 读取服务，用于在启用新版本提交后主动失效本机缓存。
     */
    private final AiPromptTemplateService promptTemplateService;

    /**
     * AI 业务参数配置：用于校验场景级参数不超过全局约束（如场景每日配额不得大于用户每日总量）。
     */
    private final AiProperties properties;

    /**
     * 创建管理端配置实现。
     *
     * @param sceneConfigMapper       场景配置数据访问
     * @param promptTemplateMapper    Prompt 数据访问
     * @param promptTemplateValidator Prompt 模板变量校验器
     * @param promptTemplateService   Prompt 读取服务
     * @param properties              AI 业务参数配置
     */
    public AiAdminConfigServiceImpl(AiSceneConfigMapper sceneConfigMapper,
                                    AiPromptTemplateMapper promptTemplateMapper,
                                    AiPromptTemplateValidator promptTemplateValidator,
                                    AiPromptTemplateService promptTemplateService,
                                    AiProperties properties) {
        this.sceneConfigMapper = sceneConfigMapper;
        this.promptTemplateMapper = promptTemplateMapper;
        this.promptTemplateValidator = promptTemplateValidator;
        this.promptTemplateService = promptTemplateService;
        this.properties = properties;
    }

    /**
     * 查询全部场景配置。
     *
     * @return 场景配置列表
     */
    @Override
    public List<AiSceneConfigVO> listScenes() {
        return sceneConfigMapper.selectAll().stream().map(this::toSceneVO).toList();
    }

    /**
     * 整行更新场景配置。
     *
     * <p>数值参数为空表示沿用全局默认；非空时按全局配置校验范围，避免写入永远不生效
     * 或与全局约束冲突的值（例如场景每日配额大于用户每日总量、场景并发大于全局并发）。
     * 思考开关当前仅落库与展示，不在此处消费。</p>
     *
     * @param sceneCode 场景编码
     * @param request   场景配置更新请求
     * @return 更新后的场景配置
     */
    @Override
    public AiSceneConfigVO updateScene(String sceneCode, AiSceneUpdateRequest request) {
        AiScene scene = requireScene(sceneCode);
        validateSceneParams(request);
        int thinkingEnabled = Boolean.TRUE.equals(request.getThinkingEnabled()) ? 1 : 0;
        int updated = sceneConfigMapper.updateScene(
                scene.getCode(),
                Boolean.TRUE.equals(request.getEnabled()) ? 1 : 0,
                request.getTimeoutMs(),
                request.getMaxUserConcurrency(),
                request.getSceneDailyTokens(),
                thinkingEnabled);
        if (updated == 0) {
            // 枚举已登记但数据库缺行，属于部署/迁移缺失，按配置不存在返回 404。
            throw new BusinessException(AiErrorCode.ADMIN_CONFIG_NOT_FOUND);
        }
        AiSceneConfigDO row = sceneConfigMapper.selectBySceneCode(scene.getCode());
        if (row == null) {
            throw new BusinessException(AiErrorCode.ADMIN_CONFIG_NOT_FOUND);
        }
        log.info("AI 场景配置已更新，scene={}, enabled={}, timeoutMs={}, maxUserConcurrency={}, "
                        + "sceneDailyTokens={}, thinkingEnabled={}",
                scene.getCode(), request.getEnabled(), request.getTimeoutMs(),
                request.getMaxUserConcurrency(), request.getSceneDailyTokens(), thinkingEnabled == 1);
        return toSceneVO(row);
    }

    /**
     * 校验场景级参数与全局约束的一致性。
     *
     * <p>DTO 上的注解只约束绝对范围；这里再与当前全局配置比较：场景每日配额不得大于
     * 用户每日总量（否则用户总量先触发，场景上限形同虚设），场景并发不得大于全局并发
     * （否则用户维度先失效）。超时范围与 DTO 注解保持一致，这里再兜底一次，避免绕过
     * 接口层直接调用服务时写入非法值。</p>
     *
     * @param request 更新请求
     */
    private void validateSceneParams(AiSceneUpdateRequest request) {
        AiProperties.Quota quota = properties.getQuota();
        Integer timeoutMs = request.getTimeoutMs();
        if (timeoutMs != null && (timeoutMs < 5000 || timeoutMs > 600000)) {
            throw new BusinessException(AiErrorCode.INVALID_INPUT, "场景超时必须在 5000~600000 毫秒之间");
        }
        Integer maxUserConcurrency = request.getMaxUserConcurrency();
        if (maxUserConcurrency != null
                && (maxUserConcurrency < 1 || maxUserConcurrency > quota.getGlobalMaxConcurrency())) {
            throw new BusinessException(AiErrorCode.INVALID_INPUT,
                    "场景并发上限必须在 1 与全局并发上限之间");
        }
        Long sceneDailyTokens = request.getSceneDailyTokens();
        if (sceneDailyTokens != null
                && (sceneDailyTokens <= 0 || sceneDailyTokens > quota.getUserDailyTokens())) {
            throw new BusinessException(AiErrorCode.INVALID_INPUT,
                    "场景每日 token 上限必须为正且不大于用户每日总量");
        }
    }

    /**
     * 查询 Prompt 版本列表。
     *
     * @param sceneCode 场景编码；为空时返回全部
     * @return 版本列表
     */
    @Override
    public List<AiPromptTemplateVO> listPrompts(String sceneCode) {
        List<AiPromptTemplateDO> rows;
        if (sceneCode == null || sceneCode.isBlank()) {
            rows = promptTemplateMapper.selectAll();
        } else {
            AiScene scene = requireScene(sceneCode);
            rows = promptTemplateMapper.selectByCode(scene.getCode());
        }
        return rows.stream().map(this::toPromptVO).toList();
    }

    /**
     * 新建一个 DRAFT 状态的 Prompt 版本。
     *
     * @param request 新建请求
     * @return 新建的版本
     */
    @Override
    public AiPromptTemplateVO createPrompt(AiPromptCreateRequest request) {
        AiScene scene = requireScene(request.getSceneCode());
        String content = request.getContent() == null ? "" : request.getContent().strip();
        // 保存草稿前即校验模板变量白名单，把拼写错误和未知槽位拦在发布之前。
        promptTemplateValidator.validate(content);
        int nextVersion = promptTemplateMapper.selectMaxVersion(scene.getCode()) + 1;
        AiPromptTemplateDO row = new AiPromptTemplateDO();
        row.setCode(scene.getCode());
        row.setVersion(nextVersion);
        row.setContent(content);
        row.setStatus(STATUS_DRAFT);
        row.setRemark(request.getRemark() == null ? null : request.getRemark().strip());
        try {
            promptTemplateMapper.insert(row);
        } catch (DuplicateKeyException exception) {
            // 多实例并发创建时版本号可能撞唯一键，提示刷新后重试，避免暴露 500。
            log.warn("AI Prompt 版本并发冲突，scene={}, version={}", scene.getCode(), nextVersion);
            throw new BusinessException(AiErrorCode.ADMIN_CONFIG_CONFLICT);
        }
        log.info("AI Prompt 草稿已创建，scene={}, version={}, id={}",
                scene.getCode(), nextVersion, row.getId());
        return toPromptVO(row);
    }

    /**
     * 启用指定 Prompt 版本。
     *
     * <p>事务内先归档同场景旧 ACTIVE，再激活目标版本；任一步失败整体回滚，
     * 不会留下两个 ACTIVE 或没有 ACTIVE 的中间状态。</p>
     *
     * @param id 版本主键
     * @return 启用后的版本
     */
    @Override
    @Transactional
    public AiPromptTemplateVO activatePrompt(long id) {
        AiPromptTemplateDO row = promptTemplateMapper.selectById(id);
        if (row == null) {
            throw new BusinessException(AiErrorCode.ADMIN_CONFIG_NOT_FOUND);
        }
        // 历史数据可能包含已下线场景的 Prompt，这里再次校验，避免启用不可达配置。
        requireScene(row.getCode());
        // 启用前再次校验模板变量，防止历史遗留或直接入库的 DRAFT 含未知占位符。
        promptTemplateValidator.validate(row.getContent());
        // 锁场景配置行，串行化同场景启用；否则两个并发事务可能各激活一个版本，留下两个 ACTIVE。
        // 场景行是每个场景固定存在的一行，比锁 Prompt 行更可靠（没有 ACTIVE 时也有稳定锁对象）。
        if (sceneConfigMapper.selectBySceneCodeForUpdate(row.getCode()) == null) {
            throw new BusinessException(AiErrorCode.ADMIN_CONFIG_NOT_FOUND);
        }
        promptTemplateMapper.archiveActiveByCode(row.getCode());
        promptTemplateMapper.activateById(id);
        row.setStatus(STATUS_ACTIVE);
        evictPromptCacheAfterCommit(row.getCode());
        log.info("AI Prompt 版本已启用，scene={}, version={}, id={}",
                row.getCode(), row.getVersion(), id);
        return toPromptVO(row);
    }

    /**
     * 在事务提交后失效本机 Prompt 缓存；无活跃事务（如纯单元测试）时立即失效。
     *
     * <p>若在事务提交前就清缓存，并发读线程可能在旧事务尚未提交时读到旧版本并重新
     * 写回缓存；注册 {@code afterCommit} 回调可确保失效发生在可见性生效之后。</p>
     *
     * @param sceneCode 场景编码
     */
    private void evictPromptCacheAfterCommit(String sceneCode) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    promptTemplateService.evict(sceneCode);
                }
            });
            return;
        }
        promptTemplateService.evict(sceneCode);
    }

    /**
     * 校验场景编码必须来自枚举。
     *
     * @param sceneCode 场景编码
     * @return 匹配的场景
     */
    private AiScene requireScene(String sceneCode) {
        return AiScene.fromCode(sceneCode)
                .orElseThrow(() -> new BusinessException(AiErrorCode.INVALID_INPUT, "未知的 AI 场景编码"));
    }

    /**
     * 场景配置行转视图。
     *
     * @param row 配置行
     * @return 视图
     */
    private AiSceneConfigVO toSceneVO(AiSceneConfigDO row) {
        return new AiSceneConfigVO(
                row.getSceneCode(),
                row.isEnabledFlag(),
                row.getDescription(),
                row.getTimeoutMs(),
                row.getMaxUserConcurrency(),
                row.getSceneDailyTokens(),
                row.isThinkingEnabledFlag(),
                row.getUpdatedAt());
    }

    /**
     * Prompt 行转视图。
     *
     * @param row Prompt 行
     * @return 视图
     */
    private AiPromptTemplateVO toPromptVO(AiPromptTemplateDO row) {
        return new AiPromptTemplateVO(
                row.getId(), row.getCode(), row.getVersion(), row.getContent(),
                row.getStatus(), row.getRemark(), row.getCreatedAt());
    }
}
