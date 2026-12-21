package com.hbue.ordering.ai.model;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * AI 向量文档登记行，对应 {@code ai_db.ai_vector_document}。
 *
 * <p>每一行代表 Milvus 集合中一个已成功写入的文档：既保存它在 Milvus 中的主键
 * {@code docId}，也保存生成向量时所用文本的哈希与模型/维度/结构版本。同步任务据此
 * 做差量判断：四项均一致才跳过重建，任一项变化都触发删除旧向量并重新 embedding。</p>
 *
 * <p>本对象只是同步账本，不保存菜品名称、价格等业务字段；检索结果中的事实字段
 * 来自 Milvus 文档 metadata，最终展示或下单前仍应以 product-service 的实时数据为准。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
@Data
@TableName("ai_vector_document")
public class AiVectorDocumentDO {

    /**
     * 数据库自增主键。
     */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /**
     * Milvus 集合名；切换集合后新旧登记天然隔离，不会误删另一个集合的文档。
     */
    private String collectionName;

    /**
     * 来源类型，当前仅 {@code menu_product}。
     */
    private String sourceType;

    /**
     * 来源业务主键；{@code menu_product} 时对应 product-service 的 productId。
     */
    private Long sourceId;

    /**
     * 菜品所属档口 ID；{@code menu_product} 时为 product-service 的 windowId，测试向量为 NULL。
     *
     * <p>窗口级增量同步的唯一定位依据：窗口停用后商品服务不再返回该窗口快照，只能按
     * {@code (collection_name, source_type, window_id)} 反查该窗口曾登记过哪些 docId，
     * 才能删除对应向量。历史行在迁移后为 NULL，由一次强制全量同步回填；回填前窗口级
     * 删除只对新行生效，旧行依赖每日全量对账收敛。</p>
     */
    private Long windowId;

    /**
     * Milvus 文档主键，格式为 {@code menu:{productId}}，长度不超过集合主键列的 36 字符。
     */
    private String docId;

    /**
     * 向量化文本（菜品名、分类、档口、餐厅、位置、描述）的 SHA-256 十六进制摘要。
     */
    private String contentHash;

    /**
     * 生成向量时使用的 embedding 模型名，如 {@code qwen3-embedding:0.6b}。
     */
    private String embeddingModel;

    /**
     * 生成向量时的维度，必须与 Milvus 集合的 embedding-dimension 一致。
     */
    private Integer embeddingDimension;

    /**
     * 向量化文本与 metadata 的结构版本；文本拼接规则或字段集合变更时递增以触发全量重建。
     */
    private String schemaVersion;

    /**
     * 首次成功写入登记的时间，由数据库默认值填充。
     */
    private LocalDateTime createdAt;

    /**
     * 最近一次成功写入/更新登记的时间，由数据库默认值或 ON UPDATE 维护。
     */
    private LocalDateTime updatedAt;
}
