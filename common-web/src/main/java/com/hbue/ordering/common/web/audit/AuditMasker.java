package com.hbue.ordering.common.web.audit;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 审计快照脱敏器。
 *
 * <p>按「字段名」递归脱敏，而不是只按方法参数名判断：参数名往往是 {@code request}、
 * {@code body} 这类通用词，真正敏感的 {@code password} 藏在 DTO 内部。只按参数名过滤，
 * 一旦给改密、支付密码这类接口加上审计，密码会原样进入审计库与本地审计文件。</p>
 *
 * <p>标量（字符串、数字、布尔）原样返回，保持既有审计行的取值形态；对象、集合、数组
 * 先转成 JSON 树再递归处理，最终还原为普通 Map/List 结构返回。</p>
 *
 * <p>不能直接返回 Jackson 3 的 {@link JsonNode}：审计事件经 RocketMQ binder 用 Jackson 2
 * 序列化，JsonNode 会被当成普通 Bean 输出 {@code isInt/isLong} 等布尔字段，落库后
 * before/after 快照退化成 {@code {"int":false,...}}，审计页看不到真实状态变化。</p>
 *
 * <p>序列化失败时返回 null 而不是抛异常：审计是旁路，不能因为一个不可序列化的参数
 * 让业务请求失败；同时也不能退化为记录原始对象，那等于绕过脱敏。</p>
 *
 * @author order-system
 * @date 2026-12-03
 */
@Component
public class AuditMasker {

    /**
     * 快照字符上限。审计是给排障看的，不是业务数据备份，超长内容截断存储。
     */
    public static final int MAX_SNAPSHOT_LENGTH = 4000;

    /**
     * 脱敏后的占位值。
     */
    private static final String MASK = "***";

    /**
     * 命中即脱敏的字段名关键字（小写，包含匹配）。
     *
     * <p>包含匹配而非全等：{@code newPassword}、{@code payPassword}、{@code accessToken}
     * 这类组合字段都必须覆盖。代价是 {@code tokenCount} 这类无关字段也会被脱敏，
     * 对审计可读性影响可以接受——宁可少记一个数字，也不能漏掉一个凭据。</p>
     */
    private static final String[] SENSITIVE_KEYWORDS = {
            "password", "passwd", "pwd", "secret", "token", "credential",
            "paypassword", "idcard", "idcardno", "email", "phone", "mobile", "captcha"
    };

    /**
     * JSON 序列化器。
     */
    private final ObjectMapper objectMapper;

    /**
     * 创建脱敏器。
     *
     * @param objectMapper JSON 序列化器
     */
    public AuditMasker(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * 按默认上限脱敏。
     *
     * @param value 原始快照
     * @return 脱敏后的值；序列化失败时为 null
     */
    public Object mask(Object value) {
        return mask(value, MAX_SNAPSHOT_LENGTH);
    }

    /**
     * 脱敏并限制长度。
     *
     * @param value     原始快照
     * @param maxLength 序列化后的最大字符数
     * @return 标量原样返回；结构化数据返回脱敏后的普通 Map/List 结构；超长时返回截断字符串，失败时返回 null
     */
    public Object mask(Object value, int maxLength) {
        if (value == null) {
            return null;
        }
        // 标量没有字段可脱敏，原样返回可保持既有审计行的取值类型（数字仍是数字）。
        if (value instanceof CharSequence || value instanceof Number || value instanceof Boolean) {
            return value;
        }
        try {
            JsonNode node = objectMapper.valueToTree(value);
            maskNode(node);
            String json = objectMapper.writeValueAsString(node);
            // 超长时截断成字符串：审计库的 JSON 列有长度约束，宁可丢掉尾部也不能整条写不进去。
            if (json.length() > maxLength) {
                return json.substring(0, maxLength);
            }
            // 还原为普通 Map/List：避免 Jackson 3 JsonNode 进入下游 Jackson 2 序列化链路后被当成 Bean。
            return objectMapper.readValue(json, Object.class);
            // Jackson 3 的 JacksonException 是 RuntimeException 子类，合并为一个捕获分支即可。
            // 序列化失败（如循环引用）时返回 null，避免异常向上冒泡导致业务请求失败。
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /**
     * 对已经是 JSON 文本的快照再次脱敏。
     *
     * <p>用于读取存量数据：脱敏规则是在 2026-12-03 才加入的，此前的审计行可能包含
     * 未脱敏的密码或令牌。查询与导出都走这里，避免「页面看不到、导出能拿到」的绕过口。</p>
     *
     * <p>解析失败说明该行已被截断或本身不是合法 JSON，此时返回 null 而不是原文——
     * 截断的 JSON 里仍可能包含敏感字段的前半段，继续外泄没有意义。</p>
     *
     * @param json JSON 原文
     * @return 脱敏后的 JSON；入参为空或无法解析时为 null
     */
    public String maskJson(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            maskNode(node);
            return objectMapper.writeValueAsString(node);
        } catch (JacksonException ex) {
            return null;
        }
    }

    /**
     * 递归脱敏 JSON 树。
     *
     * <p>先收集字段名再修改：直接在遍历中替换值会触发并发修改问题。</p>
     *
     * @param node 待处理节点
     */
    private void maskNode(JsonNode node) {
        if (node instanceof ObjectNode object) {
            // Jackson 3 用 propertyNames() 取代 Jackson 2 的 fieldNames()。
            List<String> names = new ArrayList<>(object.propertyNames());
            for (String name : names) {
                if (sensitive(name)) {
                    object.put(name, MASK);
                } else {
                    maskNode(object.get(name));
                }
            }
        } else if (node instanceof ArrayNode array) {
            for (JsonNode child : array) {
                maskNode(child);
            }
        }
    }

    /**
     * 判断字段名是否命中敏感关键字。
     *
     * @param name 字段名
     * @return 需要脱敏时为 true
     */
    private static boolean sensitive(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        for (String keyword : SENSITIVE_KEYWORDS) {
            if (lower.contains(keyword)) {
                return true;
            }
        }
        return false;
    }
}
