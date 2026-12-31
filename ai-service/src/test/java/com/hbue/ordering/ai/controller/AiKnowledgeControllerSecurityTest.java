package com.hbue.ordering.ai.controller;

import com.hbue.ordering.common.web.audit.AuditCoverageExempt;
import com.hbue.ordering.common.web.audit.Audited;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 知识库管理端与检索接口角色、审计约束回归测试。
 *
 * <p>固定 G7 的治理边界：管理控制器只允许 SYSTEM_ADMIN 与 GENERAL_MANAGER，
 * 写操作进入管理审计、只读查询显式豁免；检索测试接口是任意已认证用户可用的
 * 只读查询，不得被误收紧成管理角色，也不得写入管理审计。</p>
 *
 * @author order-system
 * @date 2026-12-30
 */
class AiKnowledgeControllerSecurityTest {

    /**
     * 需要管理审计的知识库写方法。
     */
    private static final Set<String> WRITE_METHODS = Set.of(
            "create", "update", "updateStatus", "delete", "reindex", "reindexAll");

    /**
     * 需要显式豁免审计的知识库只读方法。
     */
    private static final Set<String> READ_METHODS = Set.of("list", "detail", "categories");

    /**
     * 校验管理控制器的类级角色限制与各方法审计注解。
     */
    @Test
    void adminEndpointsShouldRequireKnowledgeRolesAndAuditWrites() {
        PreAuthorize classLevel = AiKnowledgeAdminController.class.getAnnotation(PreAuthorize.class);
        assertNotNull(classLevel, "知识库管理控制器缺少类级 @PreAuthorize");
        assertTrue(classLevel.value().contains("SYSTEM_ADMIN")
                        && classLevel.value().contains("GENERAL_MANAGER"),
                "知识库管理控制器必须允许 SYSTEM_ADMIN 与 GENERAL_MANAGER");

        for (String methodName : WRITE_METHODS) {
            Method method = findMethod(AiKnowledgeAdminController.class, methodName);
            assertNotNull(method.getAnnotation(Audited.class),
                    "知识库管理写接口缺少 @Audited：" + methodName);
        }
        for (String methodName : READ_METHODS) {
            Method method = findMethod(AiKnowledgeAdminController.class, methodName);
            assertNotNull(method.getAnnotation(AuditCoverageExempt.class),
                    "知识库管理读接口缺少审计豁免说明：" + methodName);
        }
    }

    /**
     * 校验检索测试接口保持任意已认证用户可调用且只读豁免审计。
     */
    @Test
    void searchEndpointShouldStayOpenToAuthenticatedUsersAndExemptAudit() {
        assertNull(AiKnowledgeSearchController.class.getAnnotation(PreAuthorize.class),
                "知识检索接口不应设置类级角色限制");
        Method search = findMethod(AiKnowledgeSearchController.class, "search");
        assertNull(search.getAnnotation(PreAuthorize.class),
                "知识检索接口不应设置方法级角色限制");
        assertNotNull(search.getAnnotation(AuditCoverageExempt.class),
                "知识检索接口为只读查询，必须显式豁免管理审计");
    }

    /**
     * 按方法名查找控制器方法。
     *
     * @param controller 控制器类型
     * @param methodName 方法名
     * @return 方法
     */
    private Method findMethod(Class<?> controller, String methodName) {
        return Arrays.stream(controller.getDeclaredMethods())
                .filter(candidate -> candidate.getName().equals(methodName))
                .findFirst()
                .orElseThrow(() -> new AssertionError("未找到接口方法：" + methodName));
    }
}
