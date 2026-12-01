package com.hbue.ordering.common.web.handler;

import feign.FeignException;
import feign.Request;
import feign.Response;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 远程调用失败兜底处理器测试。
 *
 * <p>核心约束只有一条：下游故障不能以 HTTP 500 返回。500 会让调用方
 * 以为自己把服务写坏了，从而放弃重试；503 才是「稍后再来」的正确语义。</p>
 */
class RemoteCallExceptionHandlerTest {

    /**
     * 下游 5xx 或超时（Feign 记为 -1）应返回 503，而不是 500。
     *
     * @throws Exception MockMvc 请求执行异常
     */
    @Test
    void shouldReturnServiceUnavailableWhenDownstreamFails()
            throws Exception {
        MockMvc mockMvc = mockMvcWith(new FailingController(503));

        mockMvc.perform(get("/test/remote"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("COMMON_503"))
                .andExpect(jsonPath("$.message").value("依赖服务暂时不可用，请稍后重试"));
    }

    /**
     * 连接超时时 Feign 的状态是 -1，同样按依赖不可用处理。
     *
     * @throws Exception MockMvc 请求执行异常
     */
    @Test
    void shouldReturnServiceUnavailableWhenConnectionTimesOut()
            throws Exception {
        MockMvc mockMvc = mockMvcWith(new FailingController(-1));

        mockMvc.perform(get("/test/remote"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("COMMON_503"));
    }

    /**
     * 下游返回 404 时保留「不存在」语义，不能改写成「服务不可用」。
     *
     * <p>这条分支只在 {@code RemoteErrorDecoder} 未生效时出现；若压成 503，
     * 顾客会以为刷新重试就好，实际上资源根本不存在。</p>
     *
     * @throws Exception MockMvc 请求执行异常
     */
    @Test
    void shouldKeepNotFoundSemanticsWhenDownstreamReturns404()
            throws Exception {
        MockMvc mockMvc = mockMvcWith(new FailingController(404));

        mockMvc.perform(get("/test/remote"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("COMMON_404"));
    }

    /**
     * 下游返回 401 时保持 401，前端才会走刷新令牌而不是无限重试。
     *
     * @throws Exception MockMvc 请求执行异常
     */
    @Test
    void shouldKeepUnauthorizedSemanticsWhenDownstreamReturns401()
            throws Exception {
        MockMvc mockMvc = mockMvcWith(new FailingController(401));

        mockMvc.perform(get("/test/remote"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("COMMON_401"));
    }

    /**
     * 组装只带本处理器的 MockMvc，确保被测的是本类而不是全局兜底。
     *
     * @param controller 会抛出 Feign 异常的测试控制器
     * @return MockMvc 实例
     */
    private MockMvc mockMvcWith(FailingController controller) {
        return MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new RemoteCallExceptionHandler())
                .build();
    }

    /**
     * 固定抛出指定状态 Feign 异常的测试控制器。
     */
    @RestController
    static class FailingController {

        /**
         * 本次要伪造的下游状态码。
         */
        private final int remoteStatus;

        /**
         * 创建测试控制器。
         *
         * @param remoteStatus 下游返回的状态码，-1 表示传输层失败
         */
        FailingController(int remoteStatus) {
            this.remoteStatus = remoteStatus;
        }

        /**
         * 触发一次必定失败的远程调用。
         *
         * @return 永不到达，方法总是抛出异常
         */
        @GetMapping("/test/remote")
        public String call() {
            Request request = Request.create(
                    Request.HttpMethod.GET,
                    "http://product-service/internal/products/1",
                    Map.of(),
                    null,
                    StandardCharsets.UTF_8,
                    null
            );
            throw FeignException.errorStatus(
                    "ProductServiceClient#detail",
                    Response.builder()
                            .status(remoteStatus)
                            .reason("failure")
                            .request(request)
                            .headers(Map.of())
                            .build()
            );
        }
    }
}
