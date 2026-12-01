package com.hbue.ordering.support.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.common.web.media.FileGroup;
import com.hbue.ordering.common.web.media.ManagedFileClient;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 工单图片校验测试：确认调用方声明的是图片组，而不是在本地维护一份格式白名单。
 *
 * <p>这里是类型组校验的第一个接入点，一旦参数传错（漏传组、传错 bizType），文件服务侧的
 * 归属校验就形同虚设，因此参数本身也要断言。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
class SupportImageServiceImplTest {

    /**
     * 测试用学生编号。
     */
    private static final Long CUSTOMER_ID = 5L;

    /**
     * 第一个测试文件键。
     */
    private static final String KEY_A = "0123456789abcdef0123456789abcdef";

    /**
     * 第二个测试文件键。
     */
    private static final String KEY_B = "fedcba9876543210fedcba9876543210";

    /**
     * 第三个测试文件键。
     */
    private static final String KEY_C = "11111111111111111111111111111111";

    /**
     * 第四个测试文件键。
     */
    private static final String KEY_D = "22222222222222222222222222222222";

    /**
     * 文件归属校验客户端替身。
     */
    private final ManagedFileClient files = mock(ManagedFileClient.class);

    /**
     * 被测服务。
     */
    private final SupportImageServiceImpl service = new SupportImageServiceImpl(files, new ObjectMapper());

    /**
     * 校验时以图片组、SUPPORT_IMAGE 业务类型、空业务引用为参数。
     */
    @Test
    void shouldValidateEachKeyAsSupportImageWithinImageGroup() {
        when(files.requireFileKey(KEY_A, CUSTOMER_ID, "SUPPORT_IMAGE", null, FileGroup.IMAGE)).thenReturn(KEY_A);

        assertEquals(List.of(KEY_A), service.validateAndNormalize(List.of(KEY_A), CUSTOMER_ID));

        // 组与业务类型都要精确匹配：漏传组等于放弃类型校验。
        verify(files).requireFileKey(KEY_A, CUSTOMER_ID, "SUPPORT_IMAGE", null, FileGroup.IMAGE);
    }

    /**
     * 重复提交同一个键只校验一次，避免重复的远程调用。
     */
    @Test
    void shouldDeduplicateKeysBeforeValidating() {
        // 替身模拟真实客户端的规整行为：文件服务返回的总是小写键。
        when(files.requireFileKey(anyString(), anyLong(), anyString(), isNull(), eq(FileGroup.IMAGE)))
                .thenAnswer(invocation -> ((String) invocation.getArgument(0)).toLowerCase(java.util.Locale.ROOT));

        assertEquals(List.of(KEY_A, KEY_B),
                service.validateAndNormalize(List.of(KEY_A, KEY_B.toUpperCase(), KEY_A), CUSTOMER_ID));
        verify(files, times(2)).requireFileKey(anyString(), anyLong(), anyString(), isNull(), eq(FileGroup.IMAGE));
    }

    /**
     * 超过三张时整体拒绝，且不发起任何远程校验。
     */
    @Test
    void shouldRejectTooManyImagesWithoutRemoteCalls() {
        var exception = assertThrows(BusinessException.class, () -> service.validateAndNormalize(
                List.of(KEY_A, KEY_B, KEY_C, KEY_D), CUSTOMER_ID));

        assertEquals(CommonErrorCode.BAD_REQUEST, exception.getErrorCode());
        verify(files, never()).requireFileKey(anyString(), anyLong(), anyString(), isNull(), eq(FileGroup.IMAGE));
    }

    /**
     * 空白键在本地就被拒绝，不浪费一次远程校验。
     */
    @Test
    void shouldRejectBlankKeyLocally() {
        var exception = assertThrows(BusinessException.class,
                () -> service.validateAndNormalize(List.of("  "), CUSTOMER_ID));

        assertEquals(CommonErrorCode.BAD_REQUEST, exception.getErrorCode());
        verify(files, never()).requireFileKey(anyString(), anyLong(), anyString(), isNull(), eq(FileGroup.IMAGE));
    }

    /**
     * 任意一张校验失败即整体失败，调用方不应继续写工单。
     */
    @Test
    void shouldPropagateFileServiceRejection() {
        when(files.requireFileKey(KEY_A, CUSTOMER_ID, "SUPPORT_IMAGE", null, FileGroup.IMAGE)).thenReturn(KEY_A);
        when(files.requireFileKey(KEY_B, CUSTOMER_ID, "SUPPORT_IMAGE", null, FileGroup.IMAGE))
                .thenThrow(new BusinessException(CommonErrorCode.FORBIDDEN, "文件不属于当前上传操作，请重新上传"));

        var exception = assertThrows(BusinessException.class,
                () -> service.validateAndNormalize(List.of(KEY_A, KEY_B), CUSTOMER_ID));

        assertEquals(CommonErrorCode.FORBIDDEN, exception.getErrorCode());
    }

    /**
     * 空入参返回空列表，不发起校验。
     */
    @Test
    void shouldReturnEmptyListForEmptyInput() {
        assertTrue(service.validateAndNormalize(null, CUSTOMER_ID).isEmpty());
        assertTrue(service.validateAndNormalize(List.of(), CUSTOMER_ID).isEmpty());
        verify(files, never()).requireFileKey(anyString(), anyLong(), anyString(), isNull(), eq(FileGroup.IMAGE));
    }

    /**
     * 数据库中的键数组损坏时按无图片处理，不阻断工单主体展示。
     */
    @Test
    void shouldTreatBrokenJsonAsNoImages() {
        assertTrue(service.parseKeys("{not-json").isEmpty());
        assertEquals(List.of(KEY_A), service.parseKeys("[\"" + KEY_A + "\"]"));
        assertEquals("[\"" + KEY_A + "\"]", service.toJson(List.of(KEY_A)));
    }

    /**
     * 展示地址统一由文件键派生，不接受客户端提供的外链。
     */
    @Test
    void shouldDeriveDisplayUrlsFromKeys() {
        assertEquals(List.of("/api/files/" + KEY_A + "/content"), service.toDisplayUrls(List.of(KEY_A)));
    }
}
