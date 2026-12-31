package com.hbue.ordering.ai.controller;

import com.hbue.ordering.ai.dto.AiChatRequest;
import com.hbue.ordering.ai.dto.AiChatResponse;
import com.hbue.ordering.ai.dto.AiFeedbackSubmitRequest;
import com.hbue.ordering.ai.dto.AiFeedbackVO;
import com.hbue.ordering.ai.dto.AiMenuCard;
import com.hbue.ordering.common.response.ApiResponse;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 验证 AI HTTP 请求与响应的 JSON 字段、基础输入约束和路由媒体类型。
 *
 * <p>本类只锁定公开业务契约，不装配权限过滤链，也不验证角色授权。网络端到端流式分片
 * 由 scripts/ai-ci-smoke.py 的运行期冒烟负责。</p>
 */
class AiHttpContractTest {

    /** 与应用共享的 Jackson 3 映射器，用于校验客户端实际看到的 JSON 字段名。 */
    private final JsonMapper mapper = JsonMapper.builder().build();

    /** 普通对话请求只使用 message、conversationId、scene 三个约定字段。 */
    @Test
    void chatRequestUsesStableJsonFieldNames() throws Exception {
        String json = """
                {"message":"给我推荐清淡菜品","conversationId":"123e4567-e89b-12d3-a456-426614174000","scene":"assistant"}
                """;
        AiChatRequest request = mapper.readValue(json, AiChatRequest.class);
        assertEquals("给我推荐清淡菜品", request.getMessage());
        assertEquals("123e4567-e89b-12d3-a456-426614174000", request.getConversationId());
        assertEquals("assistant", request.getScene());
        JsonNode roundTrip = mapper.readTree(mapper.writeValueAsString(request));
        assertEquals(request.getMessage(), roundTrip.get("message").asString());
        assertEquals(request.getConversationId(), roundTrip.get("conversationId").asString());
        assertEquals(request.getScene(), roundTrip.get("scene").asString());
    }

    /** 消息不能为空，会话标识遵循 UUID 约定，合法请求可以通过 DTO 校验。 */
    @Test
    void chatRequestValidationMatchesDocumentedInputRules() {
        var factory = Validation.buildDefaultValidatorFactory();
        try {
            var validator = factory.getValidator();
            AiChatRequest valid = new AiChatRequest();
            valid.setMessage("你好");
            valid.setConversationId("123e4567-e89b-12d3-a456-426614174000");
            assertTrue(validator.validate(valid).isEmpty());

            AiChatRequest invalid = new AiChatRequest();
            invalid.setMessage(" ");
            invalid.setConversationId("not-a-uuid");
            var fields = validator.validate(invalid).stream()
                    .map(error -> error.getPropertyPath().toString()).collect(java.util.stream.Collectors.toSet());
            assertTrue(fields.contains("message"));
            assertTrue(fields.contains("conversationId"));
        } finally {
            factory.close();
        }
    }

    /** 对话和反馈成功响应保持 COMMON_000 外层结构，并保留前端需要的内层字段。 */
    @Test
    void successEnvelopeKeepsChatAndFeedbackResponseFields() throws Exception {
        var card = new AiMenuCard(7L, 8L, 9L, "清淡套餐", "一号窗口", "东区食堂",
                new BigDecimal("18.50"), null, "少油");
        var chat = new AiChatResponse("assistant", "123e4567-e89b-12d3-a456-426614174000",
                "可以试试清淡套餐。", "ollama", "qwen2.5:1.5b", 2,
                10, 5, 15, 125, 41L, List.of(card), null);
        JsonNode chatJson = mapper.readTree(mapper.writeValueAsString(ApiResponse.success(chat)));
        assertEquals("COMMON_000", chatJson.get("code").asString());
        JsonNode chatData = chatJson.get("data");
        for (String field : List.of("scene", "conversationId", "answer", "provider", "model",
                "promptVersion", "inputTokens", "outputTokens", "totalTokens", "durationMs",
                "invocationId", "cards", "memoryProposal")) {
            assertTrue(chatData.has(field), "缺少对话响应字段 " + field);
        }
        assertEquals(41, chatData.get("invocationId").asLong());
        assertEquals("清淡套餐", chatData.get("cards").get(0).get("productName").asString());

        JsonNode feedbackJson = mapper.readTree(mapper.writeValueAsString(
                ApiResponse.success(new AiFeedbackVO(3L, 41L, 1, null, null))));
        assertEquals("COMMON_000", feedbackJson.get("code").asString());
        assertEquals(41, feedbackJson.get("data").get("invocationId").asLong());
        assertEquals(1, feedbackJson.get("data").get("rating").asInt());
    }

    /** 反馈请求仍使用调用编号、评价值和可选原因三个字段。 */
    @Test
    void feedbackRequestUsesStableJsonFieldNames() throws Exception {
        var request = mapper.readValue(
                """
                {"invocationId":41,"rating":-1,"reason":"回答不完整"}
                """,
                AiFeedbackSubmitRequest.class);
        assertEquals(41L, request.getInvocationId());
        assertEquals(-1, request.getRating());
        assertEquals("回答不完整", request.getReason());
        JsonNode json = mapper.readTree(mapper.writeValueAsString(request));
        assertTrue(json.has("invocationId"));
        assertTrue(json.has("rating"));
        assertTrue(json.has("reason"));
    }

    /** 普通对话、流式对话和反馈保持既有路径及 SSE 媒体类型。 */
    @Test
    void controllerRouteContractKeepsPathsAndSseContentType() throws Exception {
        Method chat = AiChatController.class.getMethod("chat", Jwt.class, AiChatRequest.class);
        Method stream = AiChatController.class.getMethod("stream", Jwt.class, AiChatRequest.class);
        Method feedback = AiFeedbackController.class.getMethod("submit", Jwt.class, AiFeedbackSubmitRequest.class);
        assertArrayEquals(new String[]{"/chat"}, chat.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[]{"/chat/stream"}, stream.getAnnotation(PostMapping.class).value());
        assertArrayEquals(new String[]{MediaType.TEXT_EVENT_STREAM_VALUE},
                stream.getAnnotation(PostMapping.class).produces());
        assertArrayEquals(new String[]{"/feedback"}, feedback.getAnnotation(PostMapping.class).value());

        Method summary = AiFeedbackAdminController.class.getMethod("summary", Integer.class, String.class);
        assertArrayEquals(new String[]{"/summary"}, summary.getAnnotation(GetMapping.class).value());
    }
}
