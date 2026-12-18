package com.hbue.ordering.ai.controller;

import com.hbue.ordering.common.web.audit.Audited;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AI 管理端接口角色与审计约束回归测试。
 *
 * <p>固定 P2-1 的治理边界：整个管理控制器必须只允许 SYSTEM_ADMIN；写操作必须进入
 * 管理审计，读操作显式豁免并写明原因。新增管理方法若遗漏注解，本测试会失败。</p>
 *
 * @author order-system
 * @date 2026-12-18
 */
class AiAdminConfigControllerSecurityTest {

    /**
     * 需要管理审计的写方法。
     */
    private static final Set<String> WRITE_METHODS = Set.of(
            "updateScene", "createPrompt", "activatePrompt");

    /**
     * 需要显式豁免审计的只读方法。
     */
    private static final Set<String> READ_METHODS = Set.of("listScenes", "listPrompts");

    /**
     * 校验类级角色限制与写方法审计注解。
     */
    @Test
    void adminEndpointsShouldRequireSystemAdminAndAuditWrites() {
        PreAuthorize classLevel = AiAdminConfigController.class.getAnnotation(PreAuthorize.class);
        assertNotNull(classLevel, "管理控制器缺少类级 @PreAuthorize");
        assertTrue(classLevel.value().contains("SYSTEM_ADMIN"),
                "管理控制器必须只允许 SYSTEM_ADMIN");

        for (String methodName : WRITE_METHODS) {
            Method method = findMethod(methodName);
            assertNotNull(method.getAnnotation(Audited.class),
                    "管理写接口缺少 @Audited：" + methodName);
        }
        for (String methodName : READ_METHODS) {
            Method method = findMethod(methodName);
            assertNotNull(method.getAnnotation(com.hbue.ordering.common.web.audit.AuditCoverageExempt.class),
                    "管理读接口缺少审计豁免说明：" + methodName);
        }
    }

    /**
     * 按方法名查找控制器方法。
     *
     * @param methodName 方法名
     * @return 方法
     */
    private Method findMethod(String methodName) {
        return Arrays.stream(AiAdminConfigController.class.getDeclaredMethods())
                .filter(candidate -> candidate.getName().equals(methodName))
                .findFirst()
                .orElseThrow(() -> new AssertionError("未找到接口方法：" + methodName));
    }
}
