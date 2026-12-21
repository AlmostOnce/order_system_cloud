package com.hbue.ordering.ai.config;

import jakarta.annotation.PostConstruct;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/** 知识库独立配置。切块、索引批次与检索限制不改变菜单向量库参数。 */
@Data
@Component
@ConfigurationProperties(prefix = "ai.knowledge")
public class AiKnowledgeProperties {
    /** 关闭时不初始化知识集合。 */
    private boolean enabled = false;
    /** 与菜单集合分离的 Milvus 集合名。 */
    private String collectionName = "ai_knowledge_vectors_v1";
    /**
     * 知识文档允许的分类编码。
     *
     * <p>检索按分类做精确过滤，自由填写会让同一类文档分裂成多个写法，
     * 过滤时两边都对不上，因此分类收敛为有限白名单：新增分类改配置即可，不改代码。
     * 管理端下拉选项由此列表返回，登记与修改都按它校验。</p>
     */
    private List<String> categories = new ArrayList<>(
            List.of("rule", "faq", "guide", "notice", "nutrition", "tang-poetry"));
    /** 文档切分参数。 */
    private Chunk chunk = new Chunk();
    /** 索引批次与租约参数。 */
    private Sync sync = new Sync();
    /** 语义检索参数。 */
    private Search search = new Search();

    /** 按 Unicode 码点控制文本块长度。 */
    @Data
    public static class Chunk {
        private int maxChars = 500;
        private int overlapChars = 80;
        private int minChars = 20;
        private int maxChunksPerDoc = 500;
        /**
         * 结构化数据集（诗词 JSON）单篇允许的块数上限。
         *
         * <p>普通文档一份几百块已属异常，因此 {@link #maxChunksPerDoc} 保持 500 不变；
         * 而诗词数据集一个文件通常包含上千首，按普通上限会被直接拒绝。
         * 该上限只对识别为诗词数据集的 JSON 生效，不放宽普通文档与 PDF 的限制。</p>
         */
        private int maxChunksPerDataset = 20000;
    }

    /** 控制单篇索引的批次、重试与租约。 */
    @Data
    public static class Sync {
        private int batchSize = 16;
        private int maxRetries = 3;
        private int lockLeaseSeconds = 600;
        private long scanIntervalMs = 300000;
    }

    /** 限制每次检索返回数量与最低相似度。 */
    @Data
    public static class Search {
        private int defaultTopK = 5;
        private int maxTopK = 15;
        private double minSimilarity = 0.35;
    }

    /** 启动时校验范围，避免错误参数导致切块停滞或检索请求过大。 */
    @PostConstruct
    public void validate() {
        // 分类白名单为空或含空项时，管理端下拉会给出不可用选项，直接拒绝启动
        if (categories == null || categories.isEmpty()
                || categories.stream().anyMatch(item -> item == null || item.isBlank() || item.strip().length() > 64)) {
            throw new IllegalArgumentException("知识库分类白名单不合法");
        }
        if (collectionName == null || collectionName.isBlank() || chunk == null || sync == null || search == null
                || chunk.maxChars < 1 || chunk.overlapChars < 0 || chunk.overlapChars >= chunk.maxChars
                || chunk.minChars < 1 || chunk.minChars > chunk.maxChars || chunk.maxChunksPerDoc < 1
                || chunk.maxChunksPerDataset < chunk.maxChunksPerDoc
                || sync.batchSize < 1 || sync.maxRetries < 1 || sync.lockLeaseSeconds < 1 || sync.scanIntervalMs < 1
                || search.defaultTopK < 1 || search.maxTopK < search.defaultTopK || !Double.isFinite(search.minSimilarity)
                || search.minSimilarity < 0 || search.minSimilarity > 1) {
            throw new IllegalArgumentException("知识库配置参数不合法");
        }
    }
}
