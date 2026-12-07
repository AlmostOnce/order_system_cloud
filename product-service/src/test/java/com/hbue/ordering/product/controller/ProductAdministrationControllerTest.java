package com.hbue.ordering.product.controller;

import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;

import java.lang.reflect.Method;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 菜单目录权限约定测试。
 *
 * <p>方案 B 把类级注解拆到方法上：档口与菜单的读取、档口资料维护、单品下架对店主与
 * 餐厅经理同时开放；分类与菜品的创建、更新、停用、换图、规格保存只归店主。
 * 这里逐方法钉住注解，防止有人把类级注解加回来导致经理重新获得写权限。</p>
 *
 * @author order-system
 * @date 2026-09-28
 */
class ProductAdministrationControllerTest {

    /** 店主与餐厅经理共同的权限表达式。 */
    private static final String BOTH = "hasAnyRole('STALL_MANAGER','RESTAURANT_MANAGER')";

    /** 仅店主的权限表达式。 */
    private static final String OWNER = "hasRole('STALL_MANAGER')";

    /**
     * 三个 Controller 都不能恢复类级注解：类级放行会把收口的写方法重新暴露给经理。
     */
    @Test
    void shouldNotHaveClassLevelAuthorization() {
        assertNull(ProductAdministrationController.class.getAnnotation(PreAuthorize.class));
        assertNull(ProductImageController.class.getAnnotation(PreAuthorize.class));
        assertNull(ProductSpecificationController.class.getAnnotation(PreAuthorize.class));
    }

    /**
     * 档口资料与所有读取接口对两种业务角色开放。
     */
    @Test
    void shouldAllowBothRolesToReadCatalogAndManageWindows() {
        assertAuthorization(ProductAdministrationController.class, "listWindows", BOTH);
        assertAuthorization(ProductAdministrationController.class, "createWindow", BOTH);
        assertAuthorization(ProductAdministrationController.class, "updateWindow", BOTH);
        assertAuthorization(ProductAdministrationController.class, "disableWindow", BOTH);
        assertAuthorization(ProductAdministrationController.class, "listCategories", BOTH);
        assertAuthorization(ProductAdministrationController.class, "listProducts", BOTH);
        assertAuthorization(ProductAdministrationController.class, "getProduct", BOTH);
        assertAuthorization(ProductImageController.class, "gallery", BOTH);
        assertAuthorization(ProductImageController.class, "window", BOTH);
        assertAuthorization(ProductSpecificationController.class, "get", BOTH);
    }

    /**
     * 分类与菜品的写操作只给店主；经理不能新建、改价、改分类、停用分类或换菜品图。
     */
    @Test
    void shouldRestrictCatalogWritesToOwner() {
        assertAuthorization(ProductAdministrationController.class, "createCategory", OWNER);
        assertAuthorization(ProductAdministrationController.class, "updateCategory", OWNER);
        assertAuthorization(ProductAdministrationController.class, "disableCategory", OWNER);
        assertAuthorization(ProductAdministrationController.class, "createProduct", OWNER);
        assertAuthorization(ProductAdministrationController.class, "updateProduct", OWNER);
        assertAuthorization(ProductImageController.class, "product", OWNER);
        assertAuthorization(ProductSpecificationController.class, "replace", OWNER);
    }

    /**
     * 单品下架是经理在菜单上唯一的写权限，保留紧急处置能力。
     */
    @Test
    void shouldAllowBothRolesToDisableProduct() {
        assertAuthorization(ProductAdministrationController.class, "disableProduct", BOTH);
    }

    /** 按方法名取注解；找不到方法与缺注解一样视为权限配置失败。 */
    private void assertAuthorization(Class<?> controller, String methodName, String expected) {
        Method method = Arrays.stream(controller.getDeclaredMethods())
                .filter(candidate -> candidate.getName().equals(methodName))
                .findFirst()
                .orElseThrow(() -> new AssertionError(controller.getSimpleName() + "." + methodName + " 不存在"));
        PreAuthorize authorization = method.getAnnotation(PreAuthorize.class);
        assertNotNull(authorization, controller.getSimpleName() + "." + methodName + " 缺少权限注解");
        assertEquals(expected, authorization.value(), controller.getSimpleName() + "." + methodName);
    }
}
