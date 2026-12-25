package com.hbue.ordering.search.support;

import org.junit.jupiter.api.Test;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import com.hbue.ordering.product.api.dto.SearchContextTurn;
import com.hbue.ordering.product.api.dto.SearchIntent;
import com.hbue.ordering.product.api.support.SearchContextSlotMerger;
import com.hbue.ordering.product.api.support.SearchIntentNormalizer;
import com.hbue.ordering.product.api.support.TasteTagVocabulary;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * D-EVAL 离线评测脚本与 Java 生产实现的口径对拍测试。
 *
 * <p>背景：评测集与首轮离线基线（120 条真实 LLM 推理 + 真实 ES/Milvus 检索）由
 * {@code scripts/eval/run_search_eval.py} 在直连底层中间件模式下跑出，脚本内移植了
 * 意图解析归一化、多轮槽位合并与 RRF 融合逻辑。为防止「Python 移植偏差导致基线数字失真」，
 * 本测试直接调用 search-service / product-api 中真实的生产类，对结果文件里的原始 LLM 输出
 * 与两路候选池做全量重算并逐字段比对。</p>
 *
 * <p>边界说明：本测试只读取已落盘的 JSON 与 Python 源码，不发起任何网络请求、不启动 Spring
 * 容器、不依赖数据库或 Ollama，可在离线 Maven 测试中稳定重复执行。仅当对拍全部通过时，
 * 离线报告中的 Python 侧意图与 RRF 结果才可视为与 Java 生产口径一致。</p>
 *
 * @author order-system
 * @date 2026-12-25
 */
class SearchEvalJavaParityTest {

    /**
     * 与 {@code AiSearchIntentServiceImpl} 一致的 JSON 解析器与价格/编号正则。
     */
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern PRICE_NUMBER_PATTERN = Pattern.compile("-?\\d+(?:\\.\\d+)?");
    private static final Pattern ID_NUMBER_PATTERN = Pattern.compile("-?\\d+");

    /**
     * 校验 Python 脚本使用的受控口味词表与 Java {@link TasteTagVocabulary#allTags()} 完全一致。
     *
     * @throws IOException 读取脚本文件失败时抛出
     */
    @Test
    void shouldMatchTasteTagVocabularyBetweenJavaAndPython() throws IOException {
        Path script = resolveEvalFile("run_search_eval.py");
        String source = Files.readString(script, StandardCharsets.UTF_8);
        // 从 Python 的四个分类列表字面量中提取全部编码字面量，避免测试手工复制第二份清单再次漂移。
        Set<String> pythonTags = new TreeSet<>();
        for (String listName : List.of("SPICE_TAGS", "SUGAR_TAGS", "TEMP_TAGS", "FLAVOR_TAGS")) {
            Matcher matcher = Pattern.compile(listName + "\\s*=\\s*\\[(.*?)\\]", Pattern.DOTALL)
                    .matcher(source);
            assertTrue(matcher.find(), "Python 脚本中未找到词表列表：" + listName);
            Matcher itemMatcher = Pattern.compile("'([^']+)'").matcher(matcher.group(1));
            while (itemMatcher.find()) {
                pythonTags.add(itemMatcher.group(1));
            }
        }
        assertEquals(new TreeSet<>(TasteTagVocabulary.allTags()), pythonTags,
                "Java TasteTagVocabulary.allTags() 与 Python ALL_TAGS 不一致");
    }

    /**
     * 用 Java 真实解析 + 归一化 + 多轮槽位合并管线重算 120 条 LLM 原始输出，逐字段比对 llmIntent。
     *
     * <p>比对规则：字符串列表按顺序精确相等（顺序影响关键词权重与 ES should 顺序）；价格使用
     * {@link BigDecimal#compareTo} 比较数值（消除 15 与 15.00 标度差异）；窗口/分类编号要求值相等。</p>
     *
     * @throws IOException 读取数据或结果 JSON 失败时抛出
     */
    @Test
    void shouldMatchJavaIntentPipelineAgainstPythonLlmIntent() throws IOException {
        JsonNode datasetCases = loadArray(resolveEvalFile("data/search_eval_v1.json"), "cases");
        Map<String, JsonNode> resultsById = indexById(loadArray(
                resolveEvalFile("results/search_eval_results.json"), "cases"));
        assertEquals(120, datasetCases.size(), "评测集应为 120 条标注用例");

        List<String> mismatches = new ArrayList<>();
        for (JsonNode caseNode : datasetCases) {
            String id = caseNode.get("id").asString();
            JsonNode resultNode = resultsById.get(id);
            assertNotNull(resultNode, "结果文件缺少用例：" + id);

            List<SearchContextTurn> rawContext = readContext(caseNode.get("context"));
            String query = caseNode.get("query").asString();
            SearchIntent javaIntent = runJavaParseIntent(resultNode.get("llmRaw").asString(), query, rawContext);
            SearchIntent pythonIntent = readIntent(resultNode.get("llmIntent"));

            assertEquals(Boolean.TRUE, resultNode.get("llmParseOk").asBoolean(),
                    () -> id + " 评测时 LLM JSON 解析未成功");
            assertNotNull(javaIntent, () -> id + " Java 解析模型原始输出返回 null");

            String diff = diffIntent(pythonIntent, javaIntent);
            if (diff != null) {
                mismatches.add(id + "(" + caseNode.get("category").asString() + "): " + diff);
            }
        }
        assertTrue(mismatches.isEmpty(),
                () -> "Java 与 Python 意图管线存在差异（共 " + mismatches.size() + " 条）：\n"
                        + mismatches.stream().limit(15).collect(Collectors.joining("\n")));
    }

    /**
     * 用 Java 生产 {@link RrfFusion#fuse} 重算默认参数（1.0 / 1.0 / k=60）融合前 10 名并逐条比对。
     *
     * @throws IOException 读取结果 JSON 失败时抛出
     */
    @Test
    void shouldMatchJavaRrfFusionAgainstPythonDefaultFusion() throws IOException {
        JsonNode resultCases = loadArray(resolveEvalFile("results/search_eval_results.json"), "cases");
        assertEquals(120, resultCases.size(), "结果文件应包含 120 条用例");

        List<String> mismatches = new ArrayList<>();
        for (JsonNode caseNode : resultCases) {
            String id = caseNode.get("id").asString();
            JsonNode prodInput = caseNode.get("prodInput");
            List<String> keywordPool = readStringArray(prodInput.get("keywordPool"));
            List<String> vectorPool = readStringArray(prodInput.get("vectorPool"));

            List<String> javaTop10 = RrfFusion.fuse(keywordPool, vectorPool, 1.0, 1.0, 60)
                    .stream().limit(10).map(RrfFusion.Fused::key).toList();
            List<String> pythonTop10 = readStringArray(prodInput.get("rrfDefaultTop10BeforeFilter"));
            if (!javaTop10.equals(pythonTop10)) {
                mismatches.add(id + ": java=" + javaTop10 + " python=" + pythonTop10);
            }
        }
        assertTrue(mismatches.isEmpty(),
                () -> "Java RrfFusion 与 Python RRF 前 10 名不一致（共 " + mismatches.size() + " 条）：\n"
                        + String.join("\n", mismatches));
    }

    /**
     * 复刻 {@code AiSearchIntentServiceImpl.parseIntent} 的完整调用顺序。
     */
    private SearchIntent runJavaParseIntent(String text, String query, List<SearchContextTurn> rawContext) {
        String json = extractJsonObject(text);
        if (json == null) {
            return null;
        }
        Map<String, Object> raw = JSON.readValue(json, new TypeReference<Map<String, Object>>() { });
        if (raw == null) {
            return null;
        }
        SearchIntent parsed = new SearchIntent(
                readStringList(raw.get("keywords")),
                readPrice(raw.get("minPrice")),
                readPrice(raw.get("maxPrice")),
                readStringList(raw.get("tasteTags")),
                readStringList(raw.get("excludeTasteTags")),
                readId(raw.get("windowId")),
                readId(raw.get("categoryId")));
        SearchIntent singleTurn = SearchIntentNormalizer.normalize(parsed, query);
        List<SearchContextTurn> cleanContext = SearchContextSlotMerger.sanitizeContext(rawContext);
        return cleanContext.isEmpty() ? singleTurn : SearchContextSlotMerger.merge(cleanContext, singleTurn, query);
    }

    /**
     * 从文本中截取首个配对的 JSON 对象（与 AiSearchIntentServiceImpl.extractJsonObject 规则一致）。
     */
    private String extractJsonObject(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        int start = text.indexOf('{');
        if (start < 0) {
            return null;
        }
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = start; i < text.length(); i++) {
            char current = text.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (current == '\\') {
                    escaped = true;
                } else if (current == '"') {
                    inString = false;
                }
                continue;
            }
            if (current == '"') {
                inString = true;
            } else if (current == '{') {
                depth++;
            } else if (current == '}') {
                depth--;
                if (depth == 0) {
                    return text.substring(start, i + 1);
                }
            }
        }
        return null;
    }

    private List<String> readStringList(Object value) {
        if (!(value instanceof List<?> values)) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (Object item : values) {
            if (item == null) {
                continue;
            }
            String text = item instanceof String string ? string : String.valueOf(item);
            if (!text.isBlank()) {
                result.add(text.trim());
            }
        }
        return result;
    }

    private BigDecimal readPrice(Object value) {
        try {
            if (value instanceof Number number) {
                return new BigDecimal(number.toString());
            }
            if (value instanceof String text) {
                Matcher matcher = PRICE_NUMBER_PATTERN.matcher(text);
                return matcher.find() ? new BigDecimal(matcher.group()) : null;
            }
        } catch (NumberFormatException exception) {
            return null;
        }
        return null;
    }

    private Long readId(Object value) {
        try {
            if (value instanceof Number number) {
                BigDecimal decimal = new BigDecimal(number.toString());
                return decimal.stripTrailingZeros().scale() > 0 ? null : decimal.longValueExact();
            }
            if (value instanceof String text) {
                Matcher matcher = ID_NUMBER_PATTERN.matcher(text);
                return matcher.find() ? Long.parseLong(matcher.group()) : null;
            }
        } catch (NumberFormatException | ArithmeticException exception) {
            return null;
        }
        return null;
    }

    /**
     * 将数据集 JSON 中的 context 数组转换为共享契约对象。
     */
    private List<SearchContextTurn> readContext(JsonNode node) {
        List<SearchContextTurn> list = new ArrayList<>();
        if (node == null || node.isNull() || !node.isArray()) {
            return list;
        }
        for (JsonNode item : node) {
            list.add(new SearchContextTurn(item.get("query").asString(), readIntent(item.get("intent"))));
        }
        return list;
    }

    /**
     * 从 JSON 节点读取 SearchIntent（仅用于测试基准比较，不进入生产链路）。
     */
    private SearchIntent readIntent(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        return new SearchIntent(
                readStringArray(node.get("keywords")),
                node.get("minPrice") == null || node.get("minPrice").isNull() ? null : new BigDecimal(node.get("minPrice").asString()),
                node.get("maxPrice") == null || node.get("maxPrice").isNull() ? null : new BigDecimal(node.get("maxPrice").asString()),
                readStringArray(node.get("tasteTags")),
                readStringArray(node.get("excludeTasteTags")),
                node.get("windowId") == null || node.get("windowId").isNull() ? null : Long.valueOf(node.get("windowId").asLong()),
                node.get("categoryId") == null || node.get("categoryId").isNull() ? null : Long.valueOf(node.get("categoryId").asLong()));
    }

    private List<String> readStringArray(JsonNode node) {
        List<String> list = new ArrayList<>();
        if (node != null && node.isArray()) {
            for (JsonNode item : node) {
                list.add(item.asString());
            }
        }
        return list;
    }

    /**
     * 比较两个意图的所有字段，完全一致返回 null，否则返回可读差异描述。
     */
    private String diffIntent(SearchIntent expected, SearchIntent actual) {
        List<String> parts = new ArrayList<>();
        if (!expected.keywords().equals(actual.keywords())) {
            parts.add("keywords expected=" + expected.keywords() + " actual=" + actual.keywords());
        }
        if (!priceEquals(expected.minPrice(), actual.minPrice())) {
            parts.add("minPrice expected=" + expected.minPrice() + " actual=" + actual.minPrice());
        }
        if (!priceEquals(expected.maxPrice(), actual.maxPrice())) {
            parts.add("maxPrice expected=" + expected.maxPrice() + " actual=" + actual.maxPrice());
        }
        if (!expected.tasteTags().equals(actual.tasteTags())) {
            parts.add("tasteTags expected=" + expected.tasteTags() + " actual=" + actual.tasteTags());
        }
        if (!expected.excludeTasteTags().equals(actual.excludeTasteTags())) {
            parts.add("excludeTasteTags expected=" + expected.excludeTasteTags() + " actual=" + actual.excludeTasteTags());
        }
        if (!java.util.Objects.equals(expected.windowId(), actual.windowId())) {
            parts.add("windowId expected=" + expected.windowId() + " actual=" + actual.windowId());
        }
        if (!java.util.Objects.equals(expected.categoryId(), actual.categoryId())) {
            parts.add("categoryId expected=" + expected.categoryId() + " actual=" + actual.categoryId());
        }
        return parts.isEmpty() ? null : String.join("; ", parts);
    }

    private boolean priceEquals(BigDecimal left, BigDecimal right) {
        return left == null ? right == null : right != null && left.compareTo(right) == 0;
    }

    private Map<String, JsonNode> indexById(JsonNode arrayNode) {
        Map<String, JsonNode> map = new java.util.LinkedHashMap<>();
        for (JsonNode node : arrayNode) {
            map.put(node.get("id").asString(), node);
        }
        return map;
    }

    private JsonNode loadArray(Path path, String field) throws IOException {
        JsonNode root = JSON.readTree(Files.readString(path, StandardCharsets.UTF_8));
        return root.get(field);
    }

    /**
     * 兼容「从仓库根目录运行 Maven」与「从 search-service 模块目录运行」两种工作目录。
     */
    private Path resolveEvalFile(String relativeToScriptsEval) throws IOException {
        String overrideDir = System.getProperty("search.eval.dir");
        List<Path> candidates = new ArrayList<>();
        if (overrideDir != null && !overrideDir.isBlank()) {
            candidates.add(Paths.get(overrideDir).resolve(relativeToScriptsEval));
        }
        candidates.add(Paths.get("scripts", "eval", relativeToScriptsEval));
        candidates.add(Paths.get("..", "scripts", "eval", relativeToScriptsEval));
        for (Path candidate : candidates) {
            if (Files.isRegularFile(candidate)) {
                return candidate.toAbsolutePath().normalize();
            }
        }
        throw new IOException("未找到评测文件：" + relativeToScriptsEval + "，当前工作目录=" + Paths.get("").toAbsolutePath());
    }
}
