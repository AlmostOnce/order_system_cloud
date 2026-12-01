package com.hbue.ordering.file.config;

import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 文件类型策略配置测试。
 *
 * <p>覆盖业务类型到组的解析、未登记类型的处理，以及启动校验的三条硬约束：
 * 缺省业务类型必须登记；不允许内联的组必须配置上传角色；业务类型不能指向未定义的组。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
class FilePolicyPropertiesTest {

    /**
     * 已登记的业务类型应解析出对应组的大小与下载方式。
     */
    @Test
    void shouldResolveGroupPolicyByBizType() {
        FilePolicyProperties properties = properties();

        FileGroupPolicy image = properties.policyOf("USER_AVATAR");
        assertEquals(DataSize.ofMegabytes(5), image.getMaxSize());
        assertTrue(image.isInline());
        assertTrue(image.allows("png"));

        FileGroupPolicy document = properties.policyOf("TICKET_ATTACHMENT");
        assertEquals(DataSize.ofMegabytes(20), document.getMaxSize());
        assertFalse(document.isInline());
        assertTrue(document.allows("PDF"));
        assertFalse(document.allows("png"));
    }

    /**
     * 未登记的业务类型没有组规则，必须返回 null 由调用方拒绝。
     */
    @Test
    void shouldReturnNullForUnknownBizType() {
        FilePolicyProperties properties = properties();

        assertNull(properties.policyOf("FOO"));
        assertNull(properties.policyOf(null));
        assertNull(properties.groupNameOf(" "));
    }

    /**
     * 未配置上传角色的组对全部角色开放；配置后要求至少命中一个。
     */
    @Test
    void shouldRestrictUploadByConfiguredRoles() {
        FilePolicyProperties properties = properties();

        // 图片组不限角色。
        assertTrue(properties.allowsUpload("USER_AVATAR", null));
        assertTrue(properties.allowsUpload("USER_AVATAR", List.of("ANY")));

        // 文档组配置了角色，大小写不同也应命中。
        assertTrue(properties.allowsUpload("TICKET_ATTACHMENT", List.of("customer")));
        assertTrue(properties.allowsUpload("TICKET_ATTACHMENT", List.of("GUEST", "SYSTEM_ADMIN")));

        // 不在列表内或没有角色声明都拒绝。
        assertFalse(properties.allowsUpload("TICKET_ATTACHMENT", List.of("GUEST")));
        assertFalse(properties.allowsUpload("TICKET_ATTACHMENT", null));
    }

    /**
     * 启动校验：不允许内联的组缺上传角色时必须失败。
     *
     * <p>这是文档组最大的风险口——漏配角色等于对任何登录用户开放 20MB 上传。</p>
     */
    @Test
    void shouldFailFastWhenNonInlineGroupHasNoUploadRoles() {
        FilePolicyProperties properties = properties();
        properties.getUploadRoles().clear();

        IllegalStateException error = assertThrows(IllegalStateException.class, properties::validate);
        assertTrue(error.getMessage().contains("DOCUMENT"), error.getMessage());
    }

    /**
     * 启动校验：业务类型指向未定义的组时必须失败，否则运行时才报「不支持」。
     */
    @Test
    void shouldFailFastWhenBizTypePointsToMissingGroup() {
        FilePolicyProperties properties = properties();
        properties.getBizTypes().put("BROKEN", "NOT_EXISTS");

        IllegalStateException error = assertThrows(IllegalStateException.class, properties::validate);
        assertTrue(error.getMessage().contains("BROKEN"), error.getMessage());
    }

    /**
     * 启动校验：缺省业务类型 {@code OTHER} 未登记时必须失败。
     *
     * <p>{@code bizType} 留空会回落到 {@code OTHER}。若它没有登记，请求会带着 null 策略走到大小校验，
     * 被兜底成 500「文件类型策略缺失」——客户端看到的是一句与自身无关的内核错误。
     * 这条校验的作用是把「配置漂移导致的 500」提前成启动失败。</p>
     */
    @Test
    void shouldFailFastWhenDefaultBizTypeMissing() {
        FilePolicyProperties properties = properties();
        properties.getBizTypes().remove(FilePolicyProperties.DEFAULT_BIZ_TYPE);

        IllegalStateException error = assertThrows(IllegalStateException.class, properties::validate);
        assertTrue(error.getMessage().contains(FilePolicyProperties.DEFAULT_BIZ_TYPE), error.getMessage());
    }

    /**
     * 配置完整时校验通过。
     */
    @Test
    void shouldPassValidationWithCompleteConfiguration() {
        properties().validate();
    }

    /**
     * 构造与默认配置等价的策略。
     *
     * @return 策略配置
     */
    private FilePolicyProperties properties() {
        FilePolicyProperties properties = new FilePolicyProperties();

        FileGroupPolicy image = new FileGroupPolicy();
        image.setLabel("图片");
        image.setExtensions(List.of("JPG", " png ", "gif", "webp"));
        image.setMaxSize(DataSize.ofMegabytes(5));
        image.setInline(true);
        properties.getGroups().put("IMAGE", image);

        FileGroupPolicy document = new FileGroupPolicy();
        document.setLabel("文档");
        document.setExtensions(List.of("pdf"));
        document.setMaxSize(DataSize.ofMegabytes(20));
        document.setInline(false);
        properties.getGroups().put("DOCUMENT", document);

        properties.getBizTypes().put(FilePolicyProperties.DEFAULT_BIZ_TYPE, "IMAGE");
        properties.getBizTypes().put("USER_AVATAR", "IMAGE");
        properties.getBizTypes().put("TICKET_ATTACHMENT", "DOCUMENT");
        properties.getUploadRoles().put("DOCUMENT", List.of("CUSTOMER", "SYSTEM_ADMIN"));
        return properties;
    }
}
