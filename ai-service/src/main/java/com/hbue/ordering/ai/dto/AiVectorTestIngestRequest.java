package com.hbue.ordering.ai.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 单条测试向量入库请求。
 *
 * <p>该接口只用于验证 ai-service → 本地 Ollama embedding → Milvus 写入链路是否连通，
 * 不依赖 product-service 的商品快照与内部令牌。写入的文档使用独立的来源类型
 * {@code test_ingest} 和测试主键前缀，不会混入菜单语义检索结果；下一次菜单向量
 * 同步会把它当作过期文档自动清理。</p>
 *
 * <p>请求不允许指定集合名、模型或 Milvus 原生过滤表达式，这些均由服务端配置决定。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
@Data
public class AiVectorTestIngestRequest {

    /**
     * 需要向量化的文本内容，必填；服务端按 Unicode 码点校验不超过 2000 个字符，
     * 空白内容会被拒绝。
     */
    @NotBlank(message = "入库内容不能为空")
    @Size(max = 2000, message = "入库内容不能超过 2000 个字符")
    private String content;

    /**
     * 可选标题；非空时会与内容一起拼接成向量化文本，并写入 metadata 的 title 字段。
     */
    @Size(max = 100, message = "标题不能超过 100 个字符")
    private String title;
}
