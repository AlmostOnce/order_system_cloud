package com.hbue.ordering.ai.support;

import java.util.ArrayList;
import java.util.List;

/**
 * 将知识文档的文本按章节与 Unicode 码点切块。每个章节独立切分，
 * 避免引用跨越标题或 PDF 页码。该类不读取文件，也不调用向量模型。
 */
public final class AiKnowledgeTextChunker {
    /** 单块最大码点数，包含重叠内容。 */
    private final int maxChars;
    /** 相邻块重复的码点数，必须小于最大长度以保证向前推进。 */
    private final int overlapChars;
    /** 去除空白后不足此长度的片段不进入索引。 */
    private final int minChars;
    /** 单文档允许的最大块数，超过时报告失败，避免生成不完整索引。 */
    private final int maxChunks;

    /**
     * 创建切块器。
     * @param maxChars 单块最大码点数
     * @param overlapChars 相邻块重叠码点数
     * @param minChars 最小有效码点数
     * @param maxChunks 单文档块数上限
     */
    public AiKnowledgeTextChunker(int maxChars, int overlapChars, int minChars, int maxChunks) {
        if (maxChars < 1 || overlapChars < 0 || overlapChars >= maxChars
                || minChars < 1 || minChars > maxChars || maxChunks < 1) {
            throw new IllegalArgumentException("知识切块参数不合法");
        }
        this.maxChars = maxChars;
        this.overlapChars = overlapChars;
        this.minChars = minChars;
        this.maxChunks = maxChunks;
    }

    /**
     * 暴露单块字数上限。
     *
     * <p>诗词数据集由解析器自行按「诗」切块，只有一处需要与普通文档对齐：
     * 单块的码点上限。因此只开放该值，不开放重叠与其他规则，避免调用方
     * 绕过 {@link #sections(List)} 完整体检块数与最小长度。</p>
     *
     * @return 单块最大码点数
     */
    public int maxChars() {
        return maxChars;
    }

    /**
     * 按 Markdown 的一级至六级标题划分章节，标题路径作为引用位置。
     * @param text 已解码的 Markdown 正文
     * @return 按原文顺序排列的块
     */
    public List<Chunk> markdown(String text) {
        if (text == null || text.isBlank()) return List.of();
        List<Section> sections = new ArrayList<>();
        String[] headings = new String[6];
        StringBuilder body = new StringBuilder();
        String section = "";
        for (String line : text.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1)) {
            int level = headingLevel(line);
            if (level == 0) {
                body.append(line).append('\n');
                continue;
            }
            // 标题变更前提交上一节，清除更深层标题，避免引用残留旧章节。
            sections.add(new Section(section, body.toString()));
            body.setLength(0);
            headings[level - 1] = line.strip().substring(level).strip();
            for (int i = level; i < headings.length; i++) headings[i] = null;
            List<String> path = new ArrayList<>();
            for (String heading : headings) {
                if (heading != null && !heading.isBlank()) path.add(heading);
            }
            section = String.join(" > ", path);
        }
        sections.add(new Section(section, body.toString()));
        return sections(sections);
    }

    /**
     * 切分纯文本，保留段落边界作为优先断点。
     * @param text 已解码的纯文本正文
     * @return 按原文顺序排列的块
     */
    public List<Chunk> plainText(String text) {
        return sections(List.of(new Section("", text)));
    }

    /**
     * 切分带位置标识的章节，也供 PDF 按页传入文本。
     * @param sections 按原文顺序排列的章节或页面
     * @return 带连续序号与引用位置的不可变块列表
     * @throws IllegalArgumentException 块数超过配置上限时拒绝返回部分结果
     */
    public List<Chunk> sections(List<Section> sections) {
        if (sections == null) return List.of();
        List<Chunk> result = new ArrayList<>();
        for (Section section : sections) {
            if (section == null || section.text() == null || section.text().isBlank()) continue;
            String normalized = section.text().replace("\r\n", "\n").replace('\r', '\n').strip();
            int[] points = normalized.codePoints().toArray();
            int start = 0;
            while (start < points.length) {
                int end = Math.min(start + maxChars, points.length);
                if (end < points.length) {
                    // 在尾部四分之一范围内优先寻找句末或换行，找不到时按码点截断。
                    int earliest = Math.max(start + overlapChars + 1, end - maxChars / 4);
                    for (int i = end - 1; i >= earliest; i--) {
                        if (isBoundary(points[i])) {
                            end = i + 1;
                            break;
                        }
                    }
                }
                String part = new String(points, start, end - start).strip();
                if (part.codePoints().filter(cp -> !Character.isWhitespace(cp)).count() >= minChars) {
                    if (result.size() >= maxChunks) throw new IllegalArgumentException("知识文档切块数量超过上限");
                    result.add(new Chunk(result.size(), section.name() == null ? "" : section.name(), part));
                }
                if (end == points.length) break;
                // 即使配置的重叠很大，也保证起点前进，避免重复切同一段。
                start = Math.max(start + 1, end - overlapChars);
            }
        }
        return List.copyOf(result);
    }

    /** 返回行首井号标题层级，普通行返回零。 */
    private int headingLevel(String line) {
        String trimmed = line.strip();
        int level = 0;
        while (level < trimmed.length() && trimmed.charAt(level) == '#') level++;
        return level > 0 && level <= 6 && level < trimmed.length()
                && Character.isWhitespace(trimmed.charAt(level)) ? level : 0;
    }

    /** 判断适合结束片段的中文或英文标点及段落边界。 */
    private boolean isBoundary(int point) {
        return point == '\n' || point == '。' || point == '！' || point == '？'
                || point == '；' || point == '.' || point == '!' || point == '?' || point == ';';
    }

    /**
     * 待切分的章节或页面。
     * @param name 引用位置，例如退款规则章节路径或第 3 页
     * @param text 对应正文
     */
    public record Section(String name, String text) {}

    /**
     * 文档中的一个文本块。
     * @param index 文档内从零开始的连续序号
     * @param section 引用章节或页码
     * @param text 用于后续向量化的正文
     */
    public record Chunk(int index, String section, String text) {}
}
