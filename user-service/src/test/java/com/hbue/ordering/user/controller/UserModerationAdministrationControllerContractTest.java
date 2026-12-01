package com.hbue.ordering.user.controller;

import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 账号处置接口契约测试。
 *
 * <p>头像重置是处置敏感动作，角色表达式与路径一旦被放宽或改写，
 * 前端按钮会指向另一个语义。这里用反射直接断言注解，不启动 Spring 容器。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
class UserModerationAdministrationControllerContractTest {

    /**
     * 处置接口只允许系统管理员调用，且门禁挂在类级，避免新增方法漏配。
     */
    @Test
    void shouldRequireSystemAdmin() {
        assertEquals("hasRole('SYSTEM_ADMIN')", UserModerationAdministrationController.class
                .getAnnotation(PreAuthorize.class).value());
    }

    /**
     * 路径与前端调用保持一致：POST /users/{userUuid}/avatar/reset。
     */
    @Test
    void shouldExposeAvatarResetPath() throws NoSuchMethodException {
        assertEquals("/users", UserModerationAdministrationController.class
                .getAnnotation(RequestMapping.class).value()[0]);
        assertEquals("/{userUuid}/avatar/reset", UserModerationAdministrationController.class
                .getMethod("resetAvatar", Jwt.class, String.class)
                .getAnnotation(PostMapping.class).value()[0]);
        assertEquals("userUuid", UserModerationAdministrationController.class
                .getMethod("resetAvatar", Jwt.class, String.class)
                .getParameters()[1]
                .getAnnotation(PathVariable.class).value());
    }
}
