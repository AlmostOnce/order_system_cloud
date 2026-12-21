package com.hbue.ordering.ai.service.impl;

import com.hbue.ordering.ai.mapper.AiPromptTemplateMapper;
import com.hbue.ordering.ai.model.AiPromptTemplateDO;
import com.hbue.ordering.ai.service.AiPromptTemplateService;
import com.hbue.ordering.ai.support.AiErrorCode;
import com.hbue.ordering.ai.support.AiScene;
import com.hbue.ordering.common.core.exception.BusinessException;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Prompt 模板读取缓存单元测试。
 *
 * <p>使用可注入单调时钟验证短 TTL 命中、过期刷新、主动失效与缺失不缓存的行为。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
class AiPromptTemplateServiceImplTest {

    /**
     * 校验 TTL 内命中缓存不重复查库，过期后重新查库刷新。
     */
    @Test
    void shouldCacheWithinTtlAndRefreshAfterExpiration() {
        AiPromptTemplateMapper mapper = mock(AiPromptTemplateMapper.class);
        AtomicLong clock = new AtomicLong(0L);
        when(mapper.selectActive("assistant")).thenReturn(
                prompt(1, "第一版"),
                prompt(2, "第二版"));

        AiPromptTemplateServiceImpl service = new AiPromptTemplateServiceImpl(mapper, 30, clock::get);

        AiPromptTemplateService.ActivePrompt first = service.requireActive(AiScene.ASSISTANT);
        clock.addAndGet(TimeUnit.SECONDS.toNanos(10));
        AiPromptTemplateService.ActivePrompt cached = service.requireActive(AiScene.ASSISTANT);
        clock.addAndGet(TimeUnit.SECONDS.toNanos(25));
        AiPromptTemplateService.ActivePrompt refreshed = service.requireActive(AiScene.ASSISTANT);

        assertEquals(1, first.version());
        assertEquals(1, cached.version());
        assertEquals(2, refreshed.version());
        verify(mapper, times(2)).selectActive("assistant");
    }

    /**
     * 校验主动失效缓存后下一次读取立刻回源数据库。
     */
    @Test
    void shouldReloadImmediatelyAfterEvict() {
        AiPromptTemplateMapper mapper = mock(AiPromptTemplateMapper.class);
        AtomicLong clock = new AtomicLong(0L);
        when(mapper.selectActive("assistant")).thenReturn(
                prompt(1, "旧版"),
                prompt(2, "新版"));

        AiPromptTemplateServiceImpl service = new AiPromptTemplateServiceImpl(mapper, 30, clock::get);

        assertEquals(1, service.requireActive(AiScene.ASSISTANT).version());
        service.evict("assistant");
        assertEquals(2, service.requireActive(AiScene.ASSISTANT).version());
        verify(mapper, times(2)).selectActive("assistant");
    }

    /**
     * 校验配置缺失时不缓存，补齐后下一次请求立刻成功。
     */
    @Test
    void shouldNotCacheMissingPrompt() {
        AiPromptTemplateMapper mapper = mock(AiPromptTemplateMapper.class);
        AtomicLong clock = new AtomicLong(0L);
        when(mapper.selectActive("assistant")).thenReturn(null, prompt(1, "恢复内容"));

        AiPromptTemplateServiceImpl service = new AiPromptTemplateServiceImpl(mapper, 30, clock::get);

        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.requireActive(AiScene.ASSISTANT));
        assertEquals(AiErrorCode.PROMPT_MISSING.code(), exception.getErrorCode().code());
        assertEquals(1, service.requireActive(AiScene.ASSISTANT).version());
        verify(mapper, times(2)).selectActive("assistant");
    }

    /**
     * 构造 Prompt 行。
     *
     * @param version 版本号
     * @param content 正文
     * @return Prompt 记录
     */
    private AiPromptTemplateDO prompt(int version, String content) {
        AiPromptTemplateDO row = new AiPromptTemplateDO();
        row.setCode("assistant");
        row.setVersion(version);
        row.setContent(content);
        return row;
    }
}
