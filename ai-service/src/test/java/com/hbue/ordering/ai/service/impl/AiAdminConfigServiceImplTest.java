package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.config.AiProperties;
import com.hbue.ordering.ai.dto.AiPromptCreateRequest;
import com.hbue.ordering.ai.dto.AiPromptTemplateVO;
import com.hbue.ordering.ai.dto.AiSceneConfigVO;
import com.hbue.ordering.ai.dto.AiSceneUpdateRequest;
import com.hbue.ordering.ai.mapper.AiPromptTemplateMapper;
import com.hbue.ordering.ai.mapper.AiSceneConfigMapper;
import com.hbue.ordering.ai.model.AiPromptTemplateDO;
import com.hbue.ordering.ai.model.AiSceneConfigDO;
import com.hbue.ordering.ai.service.AiPromptTemplateService;
import com.hbue.ordering.ai.support.AiErrorCode;
import com.hbue.ordering.ai.support.AiPromptTemplateValidator;
import com.hbue.ordering.common.core.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 管理端配置服务单元测试。
 *
 * <p>固定 P2-1 的配置规则：场景编码必须来自枚举；新版本号取最大值加一且为 DRAFT；
 * 启用时先归档旧 ACTIVE 再激活目标版本；并发版本冲突转 409；配置缺失转 404。
 * 测试使用 Mapper 桩，不连接数据库。</p>
 *
 * @author order-system
 * @date 2026-12-18
 */
class AiAdminConfigServiceImplTest {

    /**
     * 场景 Mapper 桩。
     */
    private AiSceneConfigMapper sceneConfigMapper;

    /**
     * Prompt Mapper 桩。
     */
    private AiPromptTemplateMapper promptTemplateMapper;

    /**
     * Prompt 读取服务桩，用于验证启用后失效缓存。
     */
    private AiPromptTemplateService promptTemplateService;

    /**
     * 被测服务。
     */
    private AiAdminConfigServiceImpl service;

    /**
     * 测试配置：使用默认全局配额与并发上限校验场景参数。
     */
    private AiProperties properties;

    /**
     * 初始化测试依赖。
     */
    @BeforeEach
    void setUp() {
        sceneConfigMapper = mock(AiSceneConfigMapper.class);
        promptTemplateMapper = mock(AiPromptTemplateMapper.class);
        promptTemplateService = mock(AiPromptTemplateService.class);
        properties = new AiProperties();
        service = new AiAdminConfigServiceImpl(
                sceneConfigMapper,
                promptTemplateMapper,
                new AiPromptTemplateValidator(),
                promptTemplateService,
                properties);
    }

    /**
     * 校验场景列表映射启用状态。
     */
    @Test
    void shouldListScenes() {
        AiSceneConfigDO row = new AiSceneConfigDO();
        row.setSceneCode("assistant");
        row.setEnabled(1);
        row.setDescription("智能点餐助手");
        when(sceneConfigMapper.selectAll()).thenReturn(List.of(row));

        List<AiSceneConfigVO> scenes = service.listScenes();

        assertEquals(1, scenes.size());
        assertEquals("assistant", scenes.get(0).sceneCode());
        assertEquals(true, scenes.get(0).enabled());
    }

    /**
     * 校验未登记场景不能更新配置。
     */
    @Test
    void shouldRejectUnknownSceneWhenUpdating() {
        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.updateScene("unknown", sceneRequest(false)));

        assertEquals(AiErrorCode.INVALID_INPUT.code(), exception.getErrorCode().code());
        verify(sceneConfigMapper, never()).updateScene(
                anyString(), anyInt(), any(), any(), any(), anyInt());
    }

    /**
     * 校验场景行缺失时返回 404，而不是静默成功。
     */
    @Test
    void shouldReturnNotFoundWhenSceneRowMissing() {
        when(sceneConfigMapper.updateScene(eq("assistant"), eq(0), any(), any(), any(), anyInt()))
                .thenReturn(0);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.updateScene("assistant", sceneRequest(false)));

        assertEquals(AiErrorCode.ADMIN_CONFIG_NOT_FOUND.code(), exception.getErrorCode().code());
    }

    /**
     * 校验场景级运行参数写入并原样回显到视图。
     */
    @Test
    void shouldUpdateSceneParamsAndReturnView() {
        AiSceneUpdateRequest request = sceneRequest(true);
        request.setTimeoutMs(15000);
        request.setMaxUserConcurrency(2);
        request.setSceneDailyTokens(8000L);
        request.setThinkingEnabled(true);
        when(sceneConfigMapper.updateScene("assistant", 1, 15000, 2, 8000L, 1)).thenReturn(1);
        AiSceneConfigDO updated = new AiSceneConfigDO();
        updated.setSceneCode("assistant");
        updated.setEnabled(1);
        updated.setDescription("智能点餐助手");
        updated.setTimeoutMs(15000);
        updated.setMaxUserConcurrency(2);
        updated.setSceneDailyTokens(8000L);
        updated.setThinkingEnabled(1);
        when(sceneConfigMapper.selectBySceneCode("assistant")).thenReturn(updated);

        AiSceneConfigVO view = service.updateScene("assistant", request);

        assertEquals(true, view.enabled());
        assertEquals(15000, view.timeoutMs());
        assertEquals(2, view.maxUserConcurrency());
        assertEquals(8000L, view.sceneDailyTokens());
        assertEquals(true, view.thinkingEnabled());
        verify(sceneConfigMapper).updateScene("assistant", 1, 15000, 2, 8000L, 1);
    }

    /**
     * 校验场景每日配额不得大于用户每日总量，否则用户上限先触发、场景上限形同虚设。
     */
    @Test
    void shouldRejectSceneQuotaGreaterThanUserDaily() {
        AiSceneUpdateRequest request = sceneRequest(true);
        request.setSceneDailyTokens(properties.getQuota().getUserDailyTokens() + 1);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.updateScene("assistant", request));

        assertEquals(AiErrorCode.INVALID_INPUT.code(), exception.getErrorCode().code());
        verify(sceneConfigMapper, never()).updateScene(
                anyString(), anyInt(), any(), any(), any(), anyInt());
    }

    /**
     * 校验场景并发上限不得大于全局并发上限，避免用户维度先于全局维度失效。
     */
    @Test
    void shouldRejectSceneConcurrencyGreaterThanGlobal() {
        AiSceneUpdateRequest request = sceneRequest(true);
        request.setMaxUserConcurrency(properties.getQuota().getGlobalMaxConcurrency() + 1);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.updateScene("assistant", request));

        assertEquals(AiErrorCode.INVALID_INPUT.code(), exception.getErrorCode().code());
        verify(sceneConfigMapper, never()).updateScene(
                anyString(), anyInt(), any(), any(), any(), anyInt());
    }

    /**
     * 校验场景超时超出范围时拒绝，不写入数据库。
     */
    @Test
    void shouldRejectOutOfRangeTimeout() {
        AiSceneUpdateRequest request = sceneRequest(true);
        request.setTimeoutMs(1000);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.updateScene("assistant", request));

        assertEquals(AiErrorCode.INVALID_INPUT.code(), exception.getErrorCode().code());
        verify(sceneConfigMapper, never()).updateScene(
                anyString(), anyInt(), any(), any(), any(), anyInt());
    }

    /**
     * 构造只带启用状态的场景更新请求。
     *
     * @param enabled 是否启用
     * @return 请求
     */
    private AiSceneUpdateRequest sceneRequest(boolean enabled) {
        AiSceneUpdateRequest request = new AiSceneUpdateRequest();
        request.setEnabled(enabled);
        return request;
    }

    /**
     * 校验新版本号取最大值加一，状态固定 DRAFT。
     */
    @Test
    void shouldCreateDraftWithNextVersion() {
        when(promptTemplateMapper.selectMaxVersion("assistant")).thenReturn(2);
        when(promptTemplateMapper.insert(any(AiPromptTemplateDO.class))).thenAnswer(invocation -> {
            AiPromptTemplateDO row = invocation.getArgument(0);
            row.setId(9L);
            return 1;
        });
        AiPromptCreateRequest request = new AiPromptCreateRequest();
        request.setSceneCode("assistant");
        request.setContent("  新的系统提示词  ");
        request.setRemark("调整语气");

        AiPromptTemplateVO created = service.createPrompt(request);

        assertEquals(9L, created.id());
        assertEquals(3, created.version());
        assertEquals("DRAFT", created.status());
        assertEquals("新的系统提示词", created.content());
        assertEquals("调整语气", created.remark());
    }

    /**
     * 校验并发创建撞版本唯一键时返回 409。
     */
    @Test
    void shouldReturnConflictWhenVersionDuplicated() {
        when(promptTemplateMapper.selectMaxVersion("assistant")).thenReturn(2);
        when(promptTemplateMapper.insert(any(AiPromptTemplateDO.class)))
                .thenThrow(new DuplicateKeyException("duplicate version"));
        AiPromptCreateRequest request = new AiPromptCreateRequest();
        request.setSceneCode("assistant");
        request.setContent("内容");

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.createPrompt(request));

        assertEquals(AiErrorCode.ADMIN_CONFIG_CONFLICT.code(), exception.getErrorCode().code());
    }

    /**
     * 校验启用版本时先归档旧 ACTIVE 再激活目标版本。
     */
    @Test
    void shouldArchiveThenActivatePrompt() {
        AiPromptTemplateDO row = new AiPromptTemplateDO();
        row.setId(5L);
        row.setCode("assistant");
        row.setVersion(2);
        row.setContent("内容");
        row.setStatus("DRAFT");
        when(promptTemplateMapper.selectById(5L)).thenReturn(row);
        AiSceneConfigDO sceneRow = new AiSceneConfigDO();
        sceneRow.setSceneCode("assistant");
        sceneRow.setEnabled(1);
        when(sceneConfigMapper.selectBySceneCodeForUpdate("assistant")).thenReturn(sceneRow);

        AiPromptTemplateVO activated = service.activatePrompt(5L);

        assertEquals("ACTIVE", activated.status());
        verify(sceneConfigMapper).selectBySceneCodeForUpdate("assistant");
        verify(promptTemplateMapper).archiveActiveByCode("assistant");
        verify(promptTemplateMapper).activateById(5L);
        verify(promptTemplateService).evict("assistant");
    }

    /**
     * 校验新建 Prompt 时包含未登记模板变量会被拒绝，不写入数据库。
     */
    @Test
    void shouldRejectUnknownTemplateVariableWhenCreatingPrompt() {
        AiPromptCreateRequest request = new AiPromptCreateRequest();
        request.setSceneCode("assistant");
        request.setContent("你好 {{secret_token}}");

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.createPrompt(request));

        assertEquals(AiErrorCode.INVALID_INPUT.code(), exception.getErrorCode().code());
        verify(promptTemplateMapper, never()).insert(any(AiPromptTemplateDO.class));
    }

    /**
     * 校验启用历史 DRAFT 时同样拦截未登记模板变量，不触发归档与激活。
     */
    @Test
    void shouldRejectUnknownTemplateVariableWhenActivatingPrompt() {
        AiPromptTemplateDO row = new AiPromptTemplateDO();
        row.setId(8L);
        row.setCode("assistant");
        row.setVersion(4);
        row.setContent("请读取 {order_raw_sql}");
        row.setStatus("DRAFT");
        when(promptTemplateMapper.selectById(8L)).thenReturn(row);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.activatePrompt(8L));

        assertEquals(AiErrorCode.INVALID_INPUT.code(), exception.getErrorCode().code());
        verify(promptTemplateMapper, never()).archiveActiveByCode(anyString());
        verify(promptTemplateMapper, never()).activateById(any());
        verify(promptTemplateService, never()).evict(anyString());
    }

    /**
     * 校验启用不存在的版本返回 404。
     */
    @Test
    void shouldReturnNotFoundWhenActivatingMissingPrompt() {
        when(promptTemplateMapper.selectById(99L)).thenReturn(null);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.activatePrompt(99L));

        assertEquals(AiErrorCode.ADMIN_CONFIG_NOT_FOUND.code(), exception.getErrorCode().code());
    }
}
