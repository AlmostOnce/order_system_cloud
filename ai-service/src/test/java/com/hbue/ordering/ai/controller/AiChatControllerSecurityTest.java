package com.hbue.ordering.ai.controller;

import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;

import java.lang.reflect.Method;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 对话接口角色约束回归测试。
 *
 * <p>固定 D-CHAT-ROLE 决策：{@code /ai/chat} 与 {@code /ai/chat/stream}
 * 只面向学生（CUSTOMER）开放，管理侧 AI 能力后续单独开设通道。新增对话入口时
 * 必须同步补齐角色注解并更新本测试，避免管理端或其他角色误用学生对话通道。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
class AiChatControllerSecurityTest {

    /** 需要限制为 CUSTOMER 的对话方法名。 */
    private static final List<String> CUSTOMER_ONLY_METHODS = List.of("chat", "stream", "clearHistory");

    /** 校验对话与流式对话方法都带有 CUSTOMER 角色限制。 */
    @Test
    void chatEndpointsShouldRequireCustomerRole() {
        for (String methodName : CUSTOMER_ONLY_METHODS) {
            Method method = java.util.Arrays.stream(AiChatController.class.getDeclaredMethods())
                    .filter(candidate -> candidate.getName().equals(methodName))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("未找到对话接口方法：" + methodName));
            PreAuthorize annotation = method.getAnnotation(PreAuthorize.class);
            assertNotNull(annotation, "对话接口缺少 @PreAuthorize：" + methodName);
            assertEquals("hasRole('CUSTOMER')", annotation.value(),
                    "对话接口角色限制应为仅 CUSTOMER：" + methodName);
        }
    }
}
