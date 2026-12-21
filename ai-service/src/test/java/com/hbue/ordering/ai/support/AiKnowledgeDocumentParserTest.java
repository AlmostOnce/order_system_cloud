package com.hbue.ordering.ai.support;

import org.junit.jupiter.api.Test;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 验证文本原件解析后保留章节及空文档的失败行为。 */
class AiKnowledgeDocumentParserTest {
    private final AiKnowledgeDocumentParser parser = new AiKnowledgeDocumentParser(
            new AiKnowledgeTextChunker(100, 10, 1, 10));

    /** Markdown 标题作为引用位置，正文按原文顺序返回。 */
    @Test
    void parsesMarkdownStream() throws Exception {
        var input = new ByteArrayInputStream("# 退款\n## 超时\n请查看订单页面".getBytes(StandardCharsets.UTF_8));
        var chunks = parser.parse("md", input);
        assertEquals(1, chunks.size());
        assertEquals("退款 > 超时", chunks.getFirst().section());
        assertEquals("请查看订单页面", chunks.getFirst().text());
    }

    /** 空文本和不支持的格式不能被标记为索引成功。 */
    @Test
    void rejectsEmptyOrUnsupportedDocuments() {
        assertThrows(IllegalArgumentException.class,
                () -> parser.parse("txt", new ByteArrayInputStream(new byte[0])));
        assertThrows(IllegalArgumentException.class,
                () -> parser.parse("other", new ByteArrayInputStream(new byte[0])));
    }

    /** JSON 对象数组按元素成节，同一元素的字段合并在同一个块内。 */
    @Test
    void parsesJsonArrayByElement() throws Exception {
        var json = """
                [
                  {"question": "退款多久到账", "answer": "审核通过后原路退回"},
                  {"question": "如何修改送餐地址", "answer": "下单后联系档口修改"}
                ]
                """;
        var chunks = parser.parse("json", stream(json));
        assertEquals(2, chunks.size());
        assertEquals("[0]", chunks.get(0).section());
        assertEquals("question: 退款多久到账\nanswer: 审核通过后原路退回", chunks.get(0).text());
        assertEquals("[1]", chunks.get(1).section());
    }

    /** 嵌套对象与标量数组分别成节，路径保留字段层级。 */
    @Test
    void parsesNestedJsonByPath() throws Exception {
        var json = """
                {"rules": {"refund": "7 天无理由退款"}, "tags": ["退款", "售后"]}
                """;
        var chunks = parser.parse("json", stream(json));
        assertEquals(2, chunks.size());
        assertEquals("rules", chunks.get(0).section());
        assertEquals("refund: 7 天无理由退款", chunks.get(0).text());
        assertEquals("tags", chunks.get(1).section());
        assertEquals("1. 退款\n2. 售后", chunks.get(1).text());
    }

    /** 语法错误的 JSON 必须失败，不能把残缺内容写入索引。 */
    @Test
    void rejectsMalformedJson() {
        assertThrows(IllegalArgumentException.class,
                () -> parser.parse("json", stream("{\"a\": }")));
    }

    /** 诗词数据集按「一首一块」入库，标题、作者与体裁进入引用位置，诗句不被拆散。 */
    @Test
    void parsesPoemDatasetByPoem() throws Exception {
        var json = """
                [
                  {"author": "李白", "title": "静夜思", "paragraphs": ["床前明月光，疑是地上霜。", "举头望明月，低头思故乡。"]},
                  {"author": "王之涣", "title": "登鹳雀楼", "paragraphs": ["白日依山尽，黄河入海流。", "欲穷千里目，更上一层楼。"]}
                ]
                """;
        var chunks = parser.parse("json", stream(json));
        assertEquals(2, chunks.size());
        assertEquals("《静夜思》· 李白 · 五言绝句", chunks.get(0).section());
        assertEquals("床前明月光，疑是地上霜。\n举头望明月，低头思故乡。", chunks.get(0).text());
        assertEquals("《登鹳雀楼》· 王之涣 · 五言绝句", chunks.get(1).section());
        assertEquals(0, chunks.get(0).index());
        assertEquals(1, chunks.get(1).index());
    }

    /** 二十字的五言绝句不能被普通文档的最小字数规则丢掉，否则短诗永远进不了库。 */
    @Test
    void keepsShortPoemsDespiteMinChars() throws Exception {
        var strictParser = new AiKnowledgeDocumentParser(new AiKnowledgeTextChunker(100, 10, 20, 10));
        var json = """
                [{"author": "骆宾王", "title": "咏鹅", "paragraphs": ["鹅，鹅，鹅，曲项向天歌。", "白毛浮绿水，红掌拨清波。"]}]
                """;
        var chunks = strictParser.parse("json", stream(json));
        assertEquals(1, chunks.size());
        assertTrue(chunks.get(0).text().startsWith("鹅，鹅，鹅"));
    }

    /** 长诗超过单块上限时按行切窗，每块都带同一出处，且新块以上一块末行衔接。 */
    @Test
    void splitsLongPoemIntoWindows() throws Exception {
        var smallParser = new AiKnowledgeDocumentParser(new AiKnowledgeTextChunker(60, 10, 1, 10));
        List<String> lines = new ArrayList<>();
        for (int i = 1; i <= 8; i++) {
            lines.add("第" + i + "联上句五言，第" + i + "联下句五言。");
        }
        List<String> quoted = new ArrayList<>();
        for (String line : lines) quoted.add("\"" + line + "\"");
        String json = "[{\"author\": \"某诗人\", \"title\": \"长诗\", \"paragraphs\": ["
                + String.join(", ", quoted) + "]}]";

        var chunks = smallParser.parse("json", stream(json));
        assertTrue(chunks.size() > 1);
        for (var chunk : chunks) {
            assertTrue(chunk.section().startsWith("《长诗》· 某诗人"));
        }
        // 第二块以上一块末行开头，形成一行重叠，避免跨块的一联被截断
        String lastLineOfFirst = chunks.get(0).text().substring(chunks.get(0).text().lastIndexOf('\n') + 1);
        assertTrue(chunks.get(1).text().startsWith(lastLineOfFirst));
    }

    /**
     * 将字符串按 UTF-8 包装成解析器输入流。
     *
     * @param text 测试文本
     * @return 输入流
     */
    private ByteArrayInputStream stream(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }
}
