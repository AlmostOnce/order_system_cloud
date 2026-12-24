package com.hbue.ordering.ai.support;

import com.hbue.ordering.ai.model.AiTokenUsage;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 验证业务事件写入指标以及同步失败时的新鲜度保留规则。 */
class AiMetricsTest {

    /** 成功同步更新文档数与时间，失败同步只增加失败计数。 */
    @Test
    void keepsLastSuccessfulSyncWhenSyncFails() {
        var registry = new SimpleMeterRegistry();
        var metrics = metrics(registry);
        assertEquals(0, registry.get("ai.vector.sync.last.success.epoch.seconds").gauge().value());
        metrics.vectorSyncFinished(true, 120, 75);
        double lastSuccess = registry.get("ai.vector.sync.last.success.epoch.seconds").gauge().value();
        metrics.vectorSyncFinished(false, 50, 0);
        assertTrue(lastSuccess > 0);
        assertEquals(lastSuccess, registry.get("ai.vector.sync.last.success.epoch.seconds").gauge().value());
        assertEquals(75, registry.get("ai.vector.sync.documents").gauge().value());
        assertEquals(1, registry.get("ai.vector.sync.calls").tag("result", "failure").counter().count());
        registry.close();
    }

    /** 对话用量、检索命中与耗时分别登记，失败检索不增加命中数。 */
    @Test
    void recordsChatAndSearchMeasurements() {
        var registry = new SimpleMeterRegistry();
        var metrics = metrics(registry);
        metrics.chatSuccess("assistant", "ollama", "local", new AiTokenUsage(10, 5, 15), 100);
        metrics.vectorSearchFinished("menu", true, 40, 3);
        metrics.vectorSearchFinished("menu", false, 20, 0);
        assertEquals(15, registry.get("ai.chat.tokens").tags("scene", "assistant", "type", "total").counter().count());
        assertEquals(3, registry.get("ai.vector.search.hits").tag("api", "menu").counter().count());
        assertEquals(1, registry.get("ai.vector.search.duration").tags("api", "menu", "result", "success").timer().count());
        registry.close();
    }

    /** 缺少注册表时指标旁路为空操作，业务调用无需处理指标异常。 */
    @Test
    void toleratesMissingRegistry() {
        var metrics = metrics(null);
        assertDoesNotThrow(() -> {
            metrics.vectorSyncFinished(false, 0, 0);
            metrics.quotaRejected("user");
            metrics.modelAttempt("local", "model", false, false);
        });
    }

    /** 构造可控的注册表提供器，避免启动 Spring 上下文。 */
    @SuppressWarnings("unchecked")
    private AiMetrics metrics(MeterRegistry registry) {
        ObjectProvider<MeterRegistry> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(registry);
        return new AiMetrics(provider);
    }
}
