package com.hbue.ordering.search.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 搜索服务的混合检索配置。
 *
 * <p>配置分三段：{@code search.hybrid} 控制语义链路是否开启与融合参数，
 * {@code search.intent} 控制查询理解缓存。Java 字段兜底值默认关闭，运行时的默认值由
 * {@code application.yml} 注入：当前查询理解与混合检索默认开启（可用环境变量关闭退回纯关键词），
 * 口味标签硬过滤默认关闭（规格标签并集存在误杀风险，且索引映射尚未重建）。</p>
 *
 * <p>每个开关都有独立含义：先只开查询理解（S1-A）验证意图质量，再开向量召回与 RRF（S1-B）；
 * 任一阶段出问题都可以只关对应开关回到纯关键词路径。</p>
 *
 * @author order-system
 * @date 2026-12-24
 */
@Component
@ConfigurationProperties(prefix = "search")
public class SearchHybridProperties {

    /**
     * 混合检索参数。
     */
    private final Hybrid hybrid = new Hybrid();

    /**
     * 查询理解缓存参数。
     */
    private final Intent intent = new Intent();

    /**
     * 获取混合检索参数。
     *
     * @return 混合检索参数
     */
    public Hybrid getHybrid() {
        return hybrid;
    }

    /**
     * 获取查询理解缓存参数。
     *
     * @return 查询理解缓存参数
     */
    public Intent getIntent() {
        return intent;
    }

    /**
     * 混合检索开关与融合参数。
     */
    public static class Hybrid {

        /**
         * 向量召回与 RRF 融合总开关。关闭时只做关键词检索，可按意图增强过滤。
         */
        private boolean enabled;

        /**
         * 查询理解开关。可独立于 {@link #enabled} 灰度：开启后自然语言查询会先解析意图。
         */
        private boolean intentEnabled;

        /**
         * 口味标签硬过滤开关，默认开启。
         *
         * <p>依赖 ES 索引里的 {@code tasteTags}（包含过滤）与 {@code mandatoryTasteTags}
         * （排除过滤）两个 Keyword 字段。全量重建并切换别名前不要开启：旧索引文档缺少字段时
         * 包含过滤不会命中，硬过滤会把结果清空。</p>
         */
        private boolean tasteFilterEnabled = true;

        /**
         * 口味标签索引覆盖探测缓存时长（秒），默认 60。
         *
         * <p>覆盖探测用于判断某个包含类口味标签在索引中是否真有文档；无覆盖标签会被降级为
         * 软排序（{@code should} 加权）而不是硬过滤，避免候选池被清空。探测结果按标签缓存，
         * 避免每次检索都访问 ES；索引重建切换别名后最多滞后该时长生效。设为 0 表示不缓存。</p>
         */
        private int tasteCoverageCacheSeconds = 60;

        /**
         * 向量候选数量。实际取值会被夹取到 AI 服务允许的上限，避免请求被拒绝。
         */
        private int vectorTopK = 20;

        /**
         * RRF 平滑常数，取值越大越弱化名次差异。
         */
        private int rrfK = 60;

        /**
         * 关键词路权重。
         */
        private double keywordWeight = 1.0;

        /**
         * 向量路权重。
         */
        private double vectorWeight = 1.0;

        /**
         * 关键词候选池大小。深分页会按页码动态放大，但不超过 {@link #maxPoolSize}。
         */
        private int keywordPoolSize = 50;

        /**
         * 融合候选池硬上限。超过该规模不再继续召回，避免下游调用量失控。
         */
        private int maxPoolSize = 200;

        /**
         * 查询理解调用超时（毫秒）。超时按理解失败处理并回退关键词检索；本地 CPU 小模型首次未缓存推理可能 12-15 秒，默认 20000。
         */
        private int intentTimeoutMs = 20000;

        /**
         * 向量召回调用超时（毫秒）。超时按向量路失败处理，只返回关键词结果；本地热调用约 0.1 秒，默认 3000 防冷加载抖动。
         */
        private int vectorTimeoutMs = 3000;

        /**
         * 是否开启向量召回与 RRF 融合。
         *
         * @return 开启时返回 true
         */
        public boolean isEnabled() {
            return enabled;
        }

        /**
         * 设置向量召回与 RRF 融合开关。
         *
         * @param enabled 开关值
         */
        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        /**
         * 是否开启查询理解。
         *
         * @return 开启时返回 true
         */
        public boolean isIntentEnabled() {
            return intentEnabled;
        }

        /**
         * 设置查询理解开关。
         *
         * @param intentEnabled 开关值
         */
        public void setIntentEnabled(boolean intentEnabled) {
            this.intentEnabled = intentEnabled;
        }

        /**
         * 是否开启口味标签硬过滤。
         *
         * @return 开启时返回 true
         */
        public boolean isTasteFilterEnabled() {
            return tasteFilterEnabled;
        }

        /**
         * 设置口味标签硬过滤开关。
         *
         * @param tasteFilterEnabled 开关值
         */
        public void setTasteFilterEnabled(boolean tasteFilterEnabled) {
            this.tasteFilterEnabled = tasteFilterEnabled;
        }

        /**
         * 获取口味标签索引覆盖探测缓存时长。
         *
         * @return 缓存时长（秒），0 表示不缓存
         */
        public int getTasteCoverageCacheSeconds() {
            return tasteCoverageCacheSeconds;
        }

        /**
         * 设置口味标签索引覆盖探测缓存时长。
         *
         * @param tasteCoverageCacheSeconds 缓存时长（秒），0 表示不缓存
         */
        public void setTasteCoverageCacheSeconds(int tasteCoverageCacheSeconds) {
            this.tasteCoverageCacheSeconds = tasteCoverageCacheSeconds;
        }

        /**
         * 获取向量候选数量。
         *
         * @return 候选数量
         */
        public int getVectorTopK() {
            return vectorTopK;
        }

        /**
         * 设置向量候选数量。
         *
         * @param vectorTopK 候选数量
         */
        public void setVectorTopK(int vectorTopK) {
            this.vectorTopK = vectorTopK;
        }

        /**
         * 获取 RRF 平滑常数。
         *
         * @return 平滑常数
         */
        public int getRrfK() {
            return rrfK;
        }

        /**
         * 设置 RRF 平滑常数。
         *
         * @param rrfK 平滑常数
         */
        public void setRrfK(int rrfK) {
            this.rrfK = rrfK;
        }

        /**
         * 获取关键词路权重。
         *
         * @return 权重
         */
        public double getKeywordWeight() {
            return keywordWeight;
        }

        /**
         * 设置关键词路权重。
         *
         * @param keywordWeight 权重
         */
        public void setKeywordWeight(double keywordWeight) {
            this.keywordWeight = keywordWeight;
        }

        /**
         * 获取向量路权重。
         *
         * @return 权重
         */
        public double getVectorWeight() {
            return vectorWeight;
        }

        /**
         * 设置向量路权重。
         *
         * @param vectorWeight 权重
         */
        public void setVectorWeight(double vectorWeight) {
            this.vectorWeight = vectorWeight;
        }

        /**
         * 获取关键词候选池大小。
         *
         * @return 候选池大小
         */
        public int getKeywordPoolSize() {
            return keywordPoolSize;
        }

        /**
         * 设置关键词候选池大小。
         *
         * @param keywordPoolSize 候选池大小
         */
        public void setKeywordPoolSize(int keywordPoolSize) {
            this.keywordPoolSize = keywordPoolSize;
        }

        /**
         * 获取融合候选池硬上限。
         *
         * @return 候选池上限
         */
        public int getMaxPoolSize() {
            return maxPoolSize;
        }

        /**
         * 设置融合候选池硬上限。
         *
         * @param maxPoolSize 候选池上限
         */
        public void setMaxPoolSize(int maxPoolSize) {
            this.maxPoolSize = maxPoolSize;
        }

        /**
         * 获取查询理解调用超时。
         *
         * @return 超时毫秒数
         */
        public int getIntentTimeoutMs() {
            return intentTimeoutMs;
        }

        /**
         * 设置查询理解调用超时。
         *
         * @param intentTimeoutMs 超时毫秒数
         */
        public void setIntentTimeoutMs(int intentTimeoutMs) {
            this.intentTimeoutMs = intentTimeoutMs;
        }

        /**
         * 获取向量召回调用超时。
         *
         * @return 超时毫秒数
         */
        public int getVectorTimeoutMs() {
            return vectorTimeoutMs;
        }

        /**
         * 设置向量召回调用超时。
         *
         * @param vectorTimeoutMs 超时毫秒数
         */
        public void setVectorTimeoutMs(int vectorTimeoutMs) {
            this.vectorTimeoutMs = vectorTimeoutMs;
        }
    }

    /**
     * 查询理解缓存参数。
     */
    public static class Intent {

        /**
         * 意图缓存时长（小时）。缓存只存解析结果，不存用户查询原文。
         */
        private int cacheTtlHours = 24;

        /**
         * 获取意图缓存时长。
         *
         * @return 缓存时长（小时）
         */
        public int getCacheTtlHours() {
            return cacheTtlHours;
        }

        /**
         * 设置意图缓存时长。
         *
         * @param cacheTtlHours 缓存时长（小时）
         */
        public void setCacheTtlHours(int cacheTtlHours) {
            this.cacheTtlHours = cacheTtlHours;
        }
    }
}
