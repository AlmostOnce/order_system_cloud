package com.hbue.ordering.user.controller;

import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 会话治理接口契约测试。
 *
 * <p>强制下线是安全敏感动作，角色表达式与路径一旦被放宽或改写，前端按钮会指向
 * 另一个语义。这里用反射直接断言注解，不启动 Spring 容器。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
class UserSessionAdministrationControllerContractTest {

    /**
     * 强制下线只允许系统管理员调用，且门禁挂在类级，避免新增方法漏配。
     */
    @Test
    void shouldRequireSystemAdminForRevoke() {
        assertEquals("hasRole('SYSTEM_ADMIN')", UserSessionAdministrationController.class
                .getAnnotation(PreAuthorize.class).value());
    }

    /**
     * 路径与前端调用保持一致：POST /users/{userUuid}/sessions/revoke。
     */
    @Test
    void shouldExposeRevokePath() throws NoSuchMethodException {
        assertEquals("/users", UserSessionAdministrationController.class
                .getAnnotation(RequestMapping.class).value()[0]);
        assertEquals("/{userUuid}/sessions/revoke", UserSessionAdministrationController.class
                .getMethod("revokeSessions", Jwt.class, String.class)
                .getAnnotation(PostMapping.class).value()[0]);
        assertEquals("userUuid", UserSessionAdministrationController.class
                .getMethod("revokeSessions", Jwt.class, String.class)
                .getParameters()[1]
                .getAnnotation(PathVariable.class).value());
    }
}
