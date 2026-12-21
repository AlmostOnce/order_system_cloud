package com.hbue.ordering.ai.controller;

import com.hbue.ordering.common.web.audit.AuditCoverageExempt;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AI 反馈管理端控制器权限与审计注解约束测试。
 *
 * <p>确保汇总查询始终限定 {@code SYSTEM_ADMIN} 且显式标注审计豁免说明。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
class AiFeedbackAdminControllerSecurityTest {

    /**
     * 校验类级角色限制与汇总接口审计豁免。
     */
    @Test
    void summaryEndpointShouldRequireSystemAdminAndExemptAudit() throws NoSuchMethodException {
        PreAuthorize classLevel = AiFeedbackAdminController.class.getAnnotation(PreAuthorize.class);
        assertNotNull(classLevel, "反馈管理控制器缺少类级 @PreAuthorize");
        assertTrue(classLevel.value().contains("SYSTEM_ADMIN"),
                "反馈管理控制器必须只允许 SYSTEM_ADMIN");

        Method summary = AiFeedbackAdminController.class.getDeclaredMethod(
                "summary", Integer.class, String.class);
        assertNotNull(summary.getAnnotation(AuditCoverageExempt.class),
                "反馈汇总只读接口缺少审计豁免说明");
    }
}
