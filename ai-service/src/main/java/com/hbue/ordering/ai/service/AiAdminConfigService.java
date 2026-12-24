package com.hbue.ordering.ai.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.hbue.ordering.ai.model.AiSceneConfigDO;
import com.hbue.ordering.ai.dto.AiPromptCreateRequest;
import com.hbue.ordering.ai.dto.AiPromptTemplateVO;
import com.hbue.ordering.ai.dto.AiSceneConfigVO;
import com.hbue.ordering.ai.dto.AiSceneUpdateRequest;

import java.util.List;

/**
 * AI 管理端配置服务：场景启停与 Prompt 版本管理。
 *
 * <p>只允许 SYSTEM_ADMIN 调用，接口层负责角色限制，服务层负责数据校验与事务边界。
 * 场景编码必须与 {@code AiScene} 枚举一致，管理端不能新增未登记场景；Prompt 新建
 * 固定写为 DRAFT，启用时在事务内先锁场景配置行，再归档旧 ACTIVE 并激活目标版本，
 * 保证任一时刻最多一个 ACTIVE 版本。</p>
 *
 * <p>本服务不修改已产生的调用审计，也不回滚历史版本正文；配置变更只影响后续请求。</p>
 *
 * <p>接口继承 {@link IService} 复用 MyBatis-Plus 的基础单表能力；业务规则仍由下列领域方法保证，
 * 调用方不要用通用 CRUD 绕过状态与权限判断。</p>
 *
 * @author order-system
 * @date 2026-12-18
 */
public interface AiAdminConfigService extends IService<AiSceneConfigDO> {

    /**
     * 查询全部场景配置。
     *
     * @return 场景配置列表
     */
    List<AiSceneConfigVO> listScenes();

    /**
     * 整行更新场景配置：启停状态与场景级运行参数（超时、并发、每日配额、思考开关）。
     *
     * <p>数值参数传 {@code null} 表示沿用全局默认；服务层按全局配置校验取值范围，
     * 避免写入永远不生效或与全局约束冲突的值。</p>
     *
     * @param sceneCode 场景编码
     * @param request   场景配置更新请求
     * @return 更新后的场景配置
     * @throws com.hbue.ordering.common.core.exception.BusinessException 编码未登记、参数越界或场景行不存在时抛出
     */
    AiSceneConfigVO updateScene(String sceneCode, AiSceneUpdateRequest request);

    /**
     * 查询 Prompt 版本列表。
     *
     * @param sceneCode 场景编码；为空时返回全部场景版本
     * @return 版本列表
     */
    List<AiPromptTemplateVO> listPrompts(String sceneCode);

    /**
     * 新建一个 DRAFT 状态的 Prompt 版本，版本号取当前最大值加一。
     *
     * @param request 新建请求
     * @return 新建的版本
     * @throws com.hbue.ordering.common.core.exception.BusinessException 场景未登记或并发版本冲突时抛出
     */
    AiPromptTemplateVO createPrompt(AiPromptCreateRequest request);

    /**
     * 启用指定 Prompt 版本：同场景旧 ACTIVE 归档，目标版本置为 ACTIVE。
     *
     * @param id 版本主键
     * @return 启用后的版本
     * @throws com.hbue.ordering.common.core.exception.BusinessException 版本不存在时抛出
     */
    AiPromptTemplateVO activatePrompt(long id);
}
