package com.hbue.ordering.ai.controller;

import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 向量管理接口角色约束回归测试。
 *
 * <p>固定 P0-5 的边界：所有管理侧写接口必须声明 SYSTEM_ADMIN / GENERAL_MANAGER
 * 方法级角色限制，不能只依赖网关或前端隐藏。新增管理接口时必须同步更新本测试，
 * 遗漏会在测试阶段暴露，而不是上线后才发现越权入口。</p>
 *
 * @author order-system
 * @date 2026-12-18
 */
class AiVectorControllerSecurityTest {

    /**
     * 需要角色限制的管理侧方法名（含 GET 调试入口）。
     */
    private static final Set<String> MANAGEMENT_METHODS = Set.of(
            "syncMenuVectors",
            "syncMenuVectorsByGet",
            "ingestTestVector",
            "ingestTestVectorByGet",
            "searchTestVectors",
            "searchTestVectorsByGet",
            "cleanupTestVectors",
            "cleanupTestVectorsByGet");

    /**
     * 校验每个管理方法都带有管理员角色注解。
     */
    @Test
    void managementEndpointsShouldDeclareAdminRoles() {
        for (String methodName : MANAGEMENT_METHODS) {
            Method method = Arrays.stream(AiVectorController.class.getDeclaredMethods())
                    .filter(candidate -> candidate.getName().equals(methodName))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("未找到接口方法：" + methodName));
            PreAuthorize annotation = method.getAnnotation(PreAuthorize.class);
            assertNotNull(annotation, "管理接口缺少 @PreAuthorize：" + methodName);
            assertTrue(annotation.value().contains("SYSTEM_ADMIN"),
                    "管理接口缺少 SYSTEM_ADMIN 角色：" + methodName);
            assertTrue(annotation.value().contains("GENERAL_MANAGER"),
                    "管理接口缺少 GENERAL_MANAGER 角色：" + methodName);
        }
    }
}
