package com.hbue.ordering.ai.support;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 从原件流提取知识文本并切块。PDF 保留页码，Markdown 保留标题路径，
 * TXT 按正文切分，JSON 按结构路径展开；结构化数据集不套用逐字段展开：
 * 诗词数据集（元素含 title/author/paragraphs 的 JSON 数组）按「一首一块」处理，
 * 作者数据集（元素含 name/desc 的 JSON 数组）按「一位作者一块」处理。
 * 两类数据集共用 {@code ai.knowledge.chunk.max-chunks-per-dataset} 的上限，
 * 不受普通文档 500 块限制，否则上千条目的数据集在上传后必然失败。
 */
public final class AiKnowledgeDocumentParser {

    /**
     * 结构化数据集默认块数上限，与配置项 {@code ai.knowledge.chunk.max-chunks-per-dataset}
     * 的默认值一致；由索引服务按配置构造时以配置值为准。
     */
    private static final int DEFAULT_MAX_DATASET_CHUNKS = 20000;

    /**
     * JSON 允许的最大嵌套层级。
     *
     * <p>JSON 没有天然段落，深层嵌套通常意味着机器生成的大对象；继续递归会生成大量
     * 极短片段，既稀释检索效果又拖慢 embedding。超过该层级直接失败，由管理员拆分。</p>
     */
    private static final int MAX_JSON_DEPTH = 20;

    /**
     * JSON 允许展开的最大章节数。
     *
     * <p>展开后的章节数远大于普通文档段落数，超过上限说明结构过于扁平或重复，
     * 继续处理会触及单文档块数上限；这里提前失败并给出可操作提示。</p>
     */
    private static final int MAX_JSON_SECTIONS = 2000;

    /**
     * JSON 解析器只读取结构，不做业务映射，使用默认配置即可。
     */
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final AiKnowledgeTextChunker chunker;

    /**
     * 诗词数据集允许的最大块数。
     *
     * <p>与普通文档的 500 块上限分开：一份数据集文件常含上千首诗，
     * 用普通上限会在入库前就被拒绝，而放宽普通文档上限又会放过异常大文件。</p>
     */
    private final int maxDatasetChunks;

    /**
     * 用默认数据集上限创建解析器。
     * @param chunker 使用统一长度与重叠规则的切块器
     */
    public AiKnowledgeDocumentParser(AiKnowledgeTextChunker chunker) {
        this(chunker, DEFAULT_MAX_DATASET_CHUNKS);
    }

    /**
     * 创建解析器并指定数据集块数上限。
     * @param chunker 使用统一长度与重叠规则的切块器
     * @param maxDatasetChunks 诗词数据集单篇最大块数
     */
    public AiKnowledgeDocumentParser(AiKnowledgeTextChunker chunker, int maxDatasetChunks) {
        this.chunker = chunker;
        this.maxDatasetChunks = maxDatasetChunks < 1 ? DEFAULT_MAX_DATASET_CHUNKS : maxDatasetChunks;
    }

    /**
     * 解析原件。没有有效文本时报告失败，扫描版 PDF 需要另行提供文本版本。
     * @param extension 原件扩展名
     * @param input 原件流，由调用方关闭
     * @return 按原文顺序排列的文本块
     * @throws IOException 原件读取或 PDF 解析失败
     */
    public List<AiKnowledgeTextChunker.Chunk> parse(String extension, InputStream input) throws IOException {
        if (extension == null || input == null) throw new IllegalArgumentException("原件格式和内容不能为空");
        List<AiKnowledgeTextChunker.Chunk> chunks;
        switch (extension.toLowerCase(Locale.ROOT)) {
            case "pdf" -> chunks = parsePdf(input);
            case "md", "txt" -> {
                // 保留解码后的正文供段落切分，读取过程使用字符流。
                var reader = new InputStreamReader(input, StandardCharsets.UTF_8);
                var text = new StringWriter();
                reader.transferTo(text);
                chunks = extension.equalsIgnoreCase("md") ? chunker.markdown(text.toString())
                        : chunker.plainText(text.toString());
            }
            case "json" -> chunks = parseJson(input);
            default -> throw new IllegalArgumentException("不支持的知识文档格式");
        }
        if (chunks.isEmpty()) throw new IllegalArgumentException("文档未提取到有效文本，请确认是否为扫描版 PDF");
        return chunks;
    }

    /**
     * PDF 需要随机访问，先将流复制到临时文件，解析结束后清理。
     * @param input PDF 原件流
     * @return 保留页码的文本块
     */
    private List<AiKnowledgeTextChunker.Chunk> parsePdf(InputStream input) throws IOException {
        Path temporary = Files.createTempFile("ai-knowledge-", ".pdf");
        try {
            Files.copy(input, temporary, StandardCopyOption.REPLACE_EXISTING);
            try (PDDocument document = Loader.loadPDF(temporary.toFile())) {
                PDFTextStripper stripper = new PDFTextStripper();
                stripper.setSortByPosition(true);
                List<AiKnowledgeTextChunker.Section> pages = new ArrayList<>();
                for (int page = 1; page <= document.getNumberOfPages(); page++) {
                    stripper.setStartPage(page);
                    stripper.setEndPage(page);
                    pages.add(new AiKnowledgeTextChunker.Section("第 " + page + " 页", stripper.getText(document)));
                }
                return chunker.sections(pages);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /**
     * 解析 JSON 并按结构路径切块。
     *
     * <p>JSON 没有天然段落，直接整段向量化会把无关字段混进同一个块。这里先把结构展开为
     * 「路径 + 该节点的标量内容」的章节，再交给统一切块器按长度滑窗：数组元素各自成为
     * 一节，对象中的标量字段合并成一节，因此常见的
     * {@code [{"question": "...", "answer": "..."}]} 会按每条问答分别入库，长答案再由
     * 切块器按长度拆分，不会跨元素串味。</p>
     *
     * @param input JSON 原件流
     * @return 带结构路径的文本块
     * @throws IOException 流读取失败
     */
    private List<AiKnowledgeTextChunker.Chunk> parseJson(InputStream input) throws IOException {
        JsonNode root;
        try {
            root = JSON.readTree(input);
        } catch (JacksonException exception) {
            // 语法错误不写入索引：管理员修正文件后重新上传即可。
            throw new IllegalArgumentException("JSON 文件格式不正确", exception);
        }
        if (root == null || root.isNull()) {
            throw new IllegalArgumentException("JSON 文件为空");
        }
        // 诗词数据集必须先走专门分支：通用展开会把一首诗拆成
        // 「author: 李白」「paragraphs[0]: 床前明月光」这类碎片，诗句与出处分离后无法检索
        if (isPoemDataset(root)) {
            return parsePoems(root);
        }
        // 作者数据集必须排在诗词之后：诗词判定靠 paragraphs，作者判定要求没有 paragraphs，
        // 两者在结构上互斥，靠顺序即可做到零歧义
        if (isAuthorDataset(root)) {
            return parseAuthors(root);
        }
        List<AiKnowledgeTextChunker.Section> sections = new ArrayList<>();
        flattenJson(root, "", sections, 0);
        if (sections.isEmpty()) {
            throw new IllegalArgumentException("JSON 未提取到有效文本，请确认文件包含字符串或数字内容");
        }
        return chunker.sections(sections);
    }

    /**
     * 判断 JSON 是否为诗词数据集。
     *
     * <p>判定看数据结构而不是文件名：根节点为数组，且存在对象元素同时具备
     * {@code paragraphs} 数组与 {@code title} 或 {@code author} 字段。
     * 这样 chinese-poetry 一类数据集可直接上传，普通问答 JSON 仍走通用展开。</p>
     *
     * @param root JSON 根节点
     * @return 是否按诗词数据集处理
     */
    private boolean isPoemDataset(JsonNode root) {
        if (root == null || !root.isArray() || root.size() == 0) return false;
        for (JsonNode element : root) {
            if (element == null || !element.isObject()) continue;
            JsonNode paragraphs = element.get("paragraphs");
            boolean hasParagraphs = paragraphs != null && paragraphs.isArray();
            boolean hasMeta = (element.get("title") != null && !element.get("title").isNull())
                    || (element.get("author") != null && !element.get("author").isNull());
            return hasParagraphs && hasMeta;
        }
        return false;
    }

    /**
     * 判断 JSON 是否为作者数据集。
     *
     * <p>判定同样看结构而不是文件名：根节点为非空数组，对象元素同时含 {@code name}
     * 与 {@code desc} 两个标量字段，且不含 {@code paragraphs} 数组。最后一个条件用于
     * 与诗词数据集互斥，调用方必须先判诗词再判作者。</p>
     *
     * @param root JSON 根节点
     * @return 是否按作者数据集处理
     */
    private boolean isAuthorDataset(JsonNode root) {
        if (root == null || !root.isArray() || root.size() == 0) return false;
        for (JsonNode element : root) {
            if (element == null || !element.isObject()) continue;
            // 含 paragraphs 的一律按诗词处理，避免把诗集误判成作者数据
            JsonNode paragraphs = element.get("paragraphs");
            if (paragraphs != null && paragraphs.isArray()) return false;
            JsonNode name = element.get("name");
            JsonNode desc = element.get("desc");
            return name != null && name.isValueNode() && desc != null && desc.isValueNode();
        }
        return false;
    }

    /**
     * 按「一首一块」解析诗词数据集。
     *
     * <p>每首诗自成一块，块内保留全部诗句；标题与作者写入引用位置，
     * 由索引服务拼进向量文本，检索「李白写的送别诗」时才有可用的语义信号。
     * 诗内超长时按行（联）滑窗切分，并保留上一块最后一行作为衔接，
     * 避免关键的一联正好落在切点上被截断。</p>
     *
     * <p>与普通文档不同，这里不套用最小字数过滤：五言绝句整首只有二十字，
     * 按普通规则会被当成碎片丢掉。</p>
     *
     * @param root 数据集根节点
     * @return 按原顺序排列的诗句块
     */
    private List<AiKnowledgeTextChunker.Chunk> parsePoems(JsonNode root) {
        List<AiKnowledgeTextChunker.Chunk> chunks = new ArrayList<>();
        for (JsonNode element : root) {
            if (element == null || !element.isObject()) continue;
            List<String> lines = readParagraphs(element.get("paragraphs"));
            if (lines.isEmpty()) continue;

            String title = text(element, "title");
            String author = text(element, "author");
            String genre = poemGenre(lines);
            // 引用位置形如「《静夜思》· 李白 · 五言绝句」，会随块写入元数据并展示在检索结果里
            StringBuilder section = new StringBuilder("《").append(title.isEmpty() ? "佚题" : title).append("》");
            // 标题后的分隔符紧接书名号，作者与体裁之间保留空格，保持引用格式一致。
            if (!author.isEmpty()) section.append("· ").append(author);
            if (!genre.isEmpty()) section.append(" · ").append(genre);

            for (String piece : splitPoemBody(lines)) {
                if (chunks.size() >= maxDatasetChunks) {
                    throw new IllegalArgumentException("诗词数据集块数超过上限，请拆分后再上传");
                }
                chunks.add(new AiKnowledgeTextChunker.Chunk(chunks.size(), section.toString(), piece));
            }
        }
        if (chunks.isEmpty()) {
            throw new IllegalArgumentException("诗词数据集未提取到有效诗句，请确认字段为 title/author/paragraphs");
        }
        return List.copyOf(chunks);
    }

    /**
     * 按「一位作者一块」解析作者数据集。
     *
     * <p>作者数据集是单层数组，每个元素只有姓名与生平。若落入通用展开，每位作者
     * 会各占一节，三千多位作者直接超过 {@link #MAX_JSON_SECTIONS}；即使放宽章节
     * 上限，普通文档的切块上限也会拒绝整份文件。这里按作者合并成一节，一位作者
     * 通常只产生一块，个别生平超长的作者才会多块。</p>
     *
     * <p>块内重复「姓名：」行而不是只写引用位置：引用位置用于展示出处，向量化只读
     * 正文，姓名缺失时检索「李世民生平」虽能靠元数据命中，但模型无法确认这段生平
     * 属于谁，容易把不同作者的事迹混在一起回答。</p>
     *
     * @param root 数据集根节点
     * @return 按原文顺序排列的作者块
     */
    private List<AiKnowledgeTextChunker.Chunk> parseAuthors(JsonNode root) {
        List<AiKnowledgeTextChunker.Chunk> chunks = new ArrayList<>();
        for (JsonNode element : root) {
            if (element == null || !element.isObject()) continue;
            String name = text(element, "name");
            String desc = text(element, "desc");
            // 生平为空说明该条没有可检索内容；姓名缺失仍保留，用「佚名」占位而非整条丢弃
            if (desc.isEmpty()) continue;
            String displayName = name.isEmpty() ? "佚名" : name;
            String section = "作者 · " + displayName;
            for (String piece : splitAuthorDesc(displayName, desc)) {
                if (chunks.size() >= maxDatasetChunks) {
                    throw new IllegalArgumentException("作者数据集块数超过上限，请拆分后再上传");
                }
                chunks.add(new AiKnowledgeTextChunker.Chunk(chunks.size(), section,
                        "姓名：" + displayName + "\n" + piece));
            }
        }
        if (chunks.isEmpty()) {
            throw new IllegalArgumentException("作者数据集未提取到有效内容，请确认字段为 name/desc");
        }
        return List.copyOf(chunks);
    }

    /**
     * 按单块码点上限切分作者生平。
     *
     * <p>不复用 {@link #splitPoemBody(List)}：后者按行累加，只有当前块已有内容时才
     * 判断是否换块，单行本身超过上限时不做切分；而作者生平正是一整段长文本，
     * 直接套用会生成远超上限的块。</p>
     *
     * <p>切点先从窗口尾部向前回退到最近的句末标点，避免一句话被劈成两段；回退不足
     * 半个窗口时按上限硬切，防止标点紧贴窗口开头导致切出只有标点的碎片。每块都为
     * 「姓名：」行预留长度，保证整块（含姓名行）仍不超过单块上限。</p>
     *
     * @param displayName 展示用姓名，已处理「佚名」兜底
     * @param desc 作者生平原文
     * @return 按原文顺序排列的正文片段，每段非空
     */
    private List<String> splitAuthorDesc(String displayName, String desc) {
        // 姓名行与换行会一起进入块正文，预留后正文才不会把整块顶出上限
        int headerCodePoints = "姓名：".codePointCount(0, "姓名：".length())
                + displayName.codePointCount(0, displayName.length()) + 1;
        int limit = Math.max(1, chunker.maxChars() - headerCodePoints);
        List<String> pieces = new ArrayList<>();
        int start = 0;
        while (start < desc.length()) {
            int remaining = desc.codePointCount(start, desc.length());
            int end = desc.offsetByCodePoints(start, Math.min(limit, remaining));
            if (end < desc.length()) {
                int cut = sentenceEndBefore(desc, start, end);
                // 只接受退回到窗口中点之后的切点，否则宁可硬切也不产生极短碎片
                if (cut > start && cut - start >= (end - start) / 2) end = cut;
            }
            String piece = desc.substring(start, end).strip();
            if (!piece.isEmpty()) pieces.add(piece);
            start = end;
        }
        return pieces;
    }

    /**
     * 从窗口尾部向前查找最近的句末标点，返回标点之后的下标。
     *
     * @param text 被切分文本
     * @param start 窗口起点
     * @param end 窗口终点（不含）
     * @return 标点之后的下标；窗口内没有句末标点时返回 {@code end}
     */
    private int sentenceEndBefore(String text, int start, int end) {
        for (int index = end - 1; index >= start; index--) {
            char current = text.charAt(index);
            if (current == '。' || current == '！' || current == '？' || current == '；') return index + 1;
        }
        return end;
    }

    /**
     * 读取诗句段落为去空行列表。
     *
     * @param paragraphs paragraphs 节点
     * @return 非空诗句行
     */
    private List<String> readParagraphs(JsonNode paragraphs) {
        List<String> lines = new ArrayList<>();
        if (paragraphs == null || !paragraphs.isArray()) return lines;
        for (JsonNode line : paragraphs) {
            if (line == null || line.isNull()) continue;
            String text = line.asText("").strip();
            if (!text.isEmpty()) lines.add(text);
        }
        return lines;
    }

    /**
     * 按单块码点上限把整首诗切成若干块。
     *
     * <p>整首不超限时原样返回一块，这是绝大多数唐诗的情况；
     * 长诗（如《长恨歌》）才按行累加切窗，并在新窗口开头重复上一块末行，
     * 保证跨块的一联仍可被某一整块命中。</p>
     *
     * @param lines 诗句行
     * @return 按原顺序排列的块文本
     */
    private List<String> splitPoemBody(List<String> lines) {
        int limit = chunker.maxChars();
        List<String> pieces = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        String lastLine = null;
        for (String line : lines) {
            // 只有当前块已有内容且再放一行会超限时才换块，保证短诗永远不会被切开
            if (current.length() > 0 && current.length() + 1 + line.length() > limit) {
                pieces.add(current.toString());
                current.setLength(0);
                // 新块以上一块末行开头，形成一行重叠
                if (lastLine != null) current.append(lastLine);
            }
            if (current.length() > 0) current.append('\n');
            current.append(line);
            lastLine = line;
        }
        if (current.length() > 0) pieces.add(current.toString());
        return pieces;
    }

    /**
     * 按每句字数推断体裁，用于引用展示与人工核对。
     *
     * <p>规则与数据实验保持一致：每句统一为五言或七言时才谈格律，
     * 四句为绝句、八句为律诗、多于八句为排律，其余统一记「古体」。
     * 统计前去掉标点，否则句尾的句号会把五言算成六字。</p>
     *
     * @param lines 诗句行
     * @return 体裁名称；无法判断时返回「古体」
     */
    private String poemGenre(List<String> lines) {
        List<Integer> lengths = new ArrayList<>();
        for (String line : lines) {
            for (String clause : line.split("[，、；？！,;?!]")) {
                String cjk = clause.replaceAll("[^\\u3400-\\u4dbf\\u4e00-\\u9fff]", "");
                if (!cjk.isEmpty()) lengths.add(cjk.length());
            }
        }
        if (lengths.isEmpty()) return "古体";
        int perClause = lengths.get(0);
        for (int length : lengths) {
            if (length != perClause) return "古体";
        }
        if (perClause != 5 && perClause != 7) return "古体";
        String prefix = perClause == 5 ? "五言" : "七言";
        if (lengths.size() == 4) return prefix + "绝句";
        if (lengths.size() == 8) return prefix + "律诗";
        if (lengths.size() > 8) return prefix + "排律";
        return "古体";
    }

    /**
     * 读取对象字段的文本值。
     *
     * @param node 对象节点
     * @param field 字段名
     * @return 去空白后的文本，缺失时返回空串
     */
    private String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? "" : value.asText("").strip();
    }

    /**
     * 递归展开 JSON 节点。
     *
     * @param node 当前节点
     * @param path 当前节点在文档中的路径，例如 {@code faq[0].answer}
     * @param sections 输出章节
     * @param depth 当前嵌套层级，从零开始
     */
    private void flattenJson(JsonNode node, String path, List<AiKnowledgeTextChunker.Section> sections, int depth) {
        if (node == null || node.isNull()) return;
        if (depth > MAX_JSON_DEPTH) {
            throw new IllegalArgumentException("JSON 嵌套层级过深，请拆分后再上传");
        }
        if (node.isObject()) {
            flattenObject(node, path, sections, depth);
            return;
        }
        if (node.isArray()) {
            flattenArray(node, path, sections, depth);
            return;
        }
        // 字符串、数字、布尔值直接作为一节；空字符串在 addSection 中跳过。
        addSection(path, node.asText(), sections);
    }

    /**
     * 展开对象：标量字段合并成一节，嵌套对象与数组按字段路径继续递归。
     *
     * <p>合并标量字段是为了让同一对象的字段（如问答的题干与答案）落在同一个块里，
     * 避免被切块器拆到不同块后无法互相解释。</p>
     *
     * @param node 对象节点
     * @param path 对象路径
     * @param sections 输出章节
     * @param depth 当前层级
     */
    private void flattenObject(JsonNode node, String path, List<AiKnowledgeTextChunker.Section> sections, int depth) {
        StringBuilder lines = new StringBuilder();
        List<Map.Entry<String, JsonNode>> nested = new ArrayList<>();
        for (Map.Entry<String, JsonNode> entry : node.properties()) {
            JsonNode value = entry.getValue();
            if (value == null || value.isNull()) continue;
            if (value.isValueNode()) {
                lines.append(entry.getKey()).append(": ").append(value.asText()).append('\n');
            } else {
                nested.add(entry);
            }
        }
        addSection(path, lines.toString(), sections);
        for (Map.Entry<String, JsonNode> entry : nested) {
            flattenJson(entry.getValue(), childPath(path, entry.getKey()), sections, depth + 1);
        }
    }

    /**
     * 展开数组：标量数组合并成一节，对象数组按元素下标各自成节。
     *
     * @param node 数组节点
     * @param path 数组路径
     * @param sections 输出章节
     * @param depth 当前层级
     */
    private void flattenArray(JsonNode node, String path, List<AiKnowledgeTextChunker.Section> sections, int depth) {
        boolean allValues = true;
        for (JsonNode element : node) {
            if (element == null || !element.isValueNode()) {
                allValues = false;
                break;
            }
        }
        if (allValues) {
            // 标签、编码一类短数组合成一节，避免产生大量只有几个字的碎片。
            StringBuilder lines = new StringBuilder();
            int index = 0;
            for (JsonNode element : node) {
                if (element == null || element.isNull()) continue;
                lines.append(++index).append(". ").append(element.asText()).append('\n');
            }
            addSection(path, lines.toString(), sections);
            return;
        }
        int index = 0;
        for (JsonNode element : node) {
            flattenJson(element, path + "[" + index + "]", sections, depth + 1);
            index++;
        }
    }

    /**
     * 追加非空章节，并在展开数量超限时整体失败。
     *
     * @param path 章节路径
     * @param text 章节文本
     * @param sections 输出章节
     */
    private void addSection(String path, String text, List<AiKnowledgeTextChunker.Section> sections) {
        if (text == null || text.isBlank()) return;
        if (sections.size() >= MAX_JSON_SECTIONS) {
            throw new IllegalArgumentException("JSON 章节数量超过上限，请拆分后再上传");
        }
        sections.add(new AiKnowledgeTextChunker.Section(
                path == null || path.isBlank() ? "根节点" : path, text));
    }

    /**
     * 拼接子节点路径，根节点不产生前导分隔符。
     *
     * @param parent 父路径
     * @param key 字段名
     * @return 子节点路径
     */
    private String childPath(String parent, String key) {
        return parent == null || parent.isEmpty() ? key : parent + "." + key;
    }
}
