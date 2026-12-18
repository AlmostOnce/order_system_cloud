package com.hbue.ordering.ai.controller;

import com.hbue.ordering.ai.dto.AiVectorSearchRequest;
import com.hbue.ordering.ai.dto.AiVectorSearchResponse;
import com.hbue.ordering.ai.dto.AiVectorSyncResponse;
import com.hbue.ordering.ai.dto.AiVectorTestCleanupResponse;
import com.hbue.ordering.ai.dto.AiVectorTestIngestRequest;
import com.hbue.ordering.ai.dto.AiVectorTestIngestResponse;
import com.hbue.ordering.ai.dto.AiVectorTestSearchRequest;
import com.hbue.ordering.ai.dto.AiVectorTestSearchResponse;
import com.hbue.ordering.ai.service.AiVectorMenuService;
import com.hbue.ordering.common.response.ApiResponse;
import com.hbue.ordering.common.web.audit.Audited;
import com.hbue.ordering.common.web.audit.AuditCoverageExempt;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 菜单向量同步与语义检索 HTTP 入口。
 *
 * <p>同步接口会写入 Milvus 与 ai_db 登记表，属于管理侧写操作：仅 SYSTEM_ADMIN、
 * GENERAL_MANAGER 可调用，角色限制由方法级安全与数据层同步校验共同保障，不只是
 * 隐藏前端入口；同时通过 {@link Audited} 进入管理审计通道。检索接口只读，任意
 * 已认证角色可调用，显式豁免写接口审计兜底，避免只读查询刷满审计流水。</p>
 *
 * <p>接口路径在网关剥离 {@code /api} 后对齐 {@code /ai/vectors/**}；查询结果只是
 * 语义候选，菜品实时可售状态与价格仍以 product-service 为准。</p>
 *
 * @author order-system
 * @date 2026-12-17
 */
@RestController
@RequestMapping("/ai/vectors")
@Tag(name = "AI 向量接口")
public class AiVectorController {

    /**
     * 菜单向量同步与检索服务。
     */
    private final AiVectorMenuService aiVectorMenuService;

    /**
     * 创建向量控制器。
     *
     * @param aiVectorMenuService 菜单向量服务
     */
    public AiVectorController(AiVectorMenuService aiVectorMenuService) {
        this.aiVectorMenuService = aiVectorMenuService;
    }

    /**
     * 手动触发菜单向量同步。
     *
     * <p>默认执行差量对账；{@code force=true} 时忽略登记表哈希与版本强制重建全部有效
     * 菜品向量。同步失败或向量库未启用时返回 AI 业务错误码，不返回伪造的成功计数。</p>
     *
     * @param force 是否强制重建全部有效文档，默认 false
     * @return 本次同步结果摘要
     */
    @PostMapping("/menu/sync")
    @PreAuthorize("hasAnyRole('SYSTEM_ADMIN','GENERAL_MANAGER')")
    @Audited(action = "AI_VECTOR_MENU_SYNC", targetType = "AI_VECTOR_MENU")
    public ApiResponse<AiVectorSyncResponse> syncMenuVectors(
            @RequestParam(value = "force", defaultValue = "false") boolean force) {
        return ApiResponse.success(aiVectorMenuService.syncMenuVectors(force));
    }

    /**
     * 写入一条独立的测试向量文档，用于验证 embedding 与 Milvus 链路是否连通。
     *
     * <p>不依赖 product-service 快照与内部令牌，适合在尚未启动商品服务或只排查
     * Ollama/Milvus 连通性时单独调用。写入文档使用独立的 {@code test_ingest} 来源，
     * 不会出现在菜单语义检索结果中；下一次菜单向量同步会把它当作过期文档清理。
     * 属于管理侧写操作，与方法级角色限制和审计标注保持一致。</p>
     *
     * @param request 测试文本与可选标题
     * @return 本次写入的文档主键、集合、模型与耗时摘要
     */
    @PostMapping("/test/ingest")
    @PreAuthorize("hasAnyRole('SYSTEM_ADMIN','GENERAL_MANAGER')")
    @Audited(action = "AI_VECTOR_TEST_INGEST", targetType = "AI_VECTOR_TEST")
    public ApiResponse<AiVectorTestIngestResponse> ingestTestVector(
            @Valid @RequestBody AiVectorTestIngestRequest request) {
        return ApiResponse.success(aiVectorMenuService.ingestTestDocument(request));
    }

    /**
     * 检索测试入库写入的测试向量，用于验证“写入后能被语义检索命中”的完整链路。
     *
     * <p>只查询来源类型为 {@code test_ingest} 的文档，不返回真实菜品向量；只读诊断
     * 查询，显式豁免写接口审计兜底。角色限制与测试入库保持一致，仅管理员可调用。</p>
     *
     * @param request 查询词、topK 与相似度阈值
     * @return 按相似度降序排列的测试文档命中
     */
    @PostMapping("/test/search")
    @PreAuthorize("hasAnyRole('SYSTEM_ADMIN','GENERAL_MANAGER')")
    @AuditCoverageExempt("测试向量检索为只读诊断查询，不写入管理操作审计")
    public ApiResponse<AiVectorTestSearchResponse> searchTestVectors(
            @Valid @RequestBody AiVectorTestSearchRequest request) {
        return ApiResponse.success(aiVectorMenuService.searchTestVectors(request));
    }

    /**
     * 检索与查询词语义相近的菜品向量。
     *
     * <p>POST 仅用于承载结构化请求体，语义上是只读查询，因此显式豁免写接口审计兜底。
     * 返回结果包含上次同步时的价格快照，以及 {@code sourceType} 与 {@code snapshotAt}
     * 两个契约字段：前者标识来源域，后者标识快照生成时间。这两项只用于判断新鲜度和
     * 召回边界，实时价格与可售状态仍需回查商品服务，不能直接作为下单依据。</p>
     *
     * @param request 查询词、topK、相似度阈值与可选过滤条件
     * @return 按相似度降序排列的菜品候选
     */
    @PostMapping("/menu/search")
    @AuditCoverageExempt("菜单语义检索为只读查询，不写入管理操作审计")
    public ApiResponse<AiVectorSearchResponse> searchMenu(
            @Valid @RequestBody AiVectorSearchRequest request) {
        return ApiResponse.success(aiVectorMenuService.searchMenu(request));
    }

    /**
     * 通过 GET 查询参数手动触发菜单向量同步，供浏览器地址栏直接访问调试。
     *
     * <p>与 {@code POST /menu/sync} 复用同一业务方法、权限与审计标注，仅参数承载方式
     * 不同：GET 版本从查询参数绑定 {@code force}，方便在没有 API 调试工具的浏览器里
     * 直接触发。写操作复用 POST 语义，GET 入口只作为本地联调便利，令牌需要经
     * {@code access_token} 查询参数传入（由安全配置仅对 GET 放开）。</p>
     *
     * @param force 是否强制重建全部有效文档，默认 false
     * @return 本次同步结果摘要
     */
    @GetMapping("/menu/sync")
    @PreAuthorize("hasAnyRole('SYSTEM_ADMIN','GENERAL_MANAGER')")
    @Audited(action = "AI_VECTOR_MENU_SYNC", targetType = "AI_VECTOR_MENU")
    public ApiResponse<AiVectorSyncResponse> syncMenuVectorsByGet(
            @RequestParam(value = "force", defaultValue = "false") boolean force) {
        return ApiResponse.success(aiVectorMenuService.syncMenuVectors(force));
    }

    /**
     * 通过 GET 查询参数写入一条测试向量文档，便于浏览器直接验证 embed → Milvus 链路。
     *
     * <p>与 {@code POST /test/ingest} 共用同一服务逻辑、角色限制与审计动作，参数
     * {@code content}、{@code title} 通过查询串绑定并沿用 DTO 校验。查询串会进入
     * 浏览器历史和访问日志，仅用于本地测试，不要写入真实业务内容或生产令牌。</p>
     *
     * @param request 测试文本与可选标题（查询参数绑定）
     * @return 本次写入的文档主键、集合、模型与耗时摘要
     */
    @GetMapping("/test/ingest")
    @PreAuthorize("hasAnyRole('SYSTEM_ADMIN','GENERAL_MANAGER')")
    @Audited(action = "AI_VECTOR_TEST_INGEST", targetType = "AI_VECTOR_TEST")
    public ApiResponse<AiVectorTestIngestResponse> ingestTestVectorByGet(
            @Valid @ModelAttribute AiVectorTestIngestRequest request) {
        return ApiResponse.success(aiVectorMenuService.ingestTestDocument(request));
    }

    /**
     * 通过 GET 查询参数检索测试向量，便于浏览器直接验证入库后能否被命中。
     *
     * <p>与 {@code POST /test/search} 共用同一服务逻辑与角色限制，只查询来源类型为
     * {@code test_ingest} 的文档，不访问真实菜品向量；查询参数绑定后沿用 DTO 校验，
     * 校验失败按统一参数错误响应返回。</p>
     *
     * @param request 查询词、topK 与相似度阈值（查询参数绑定）
     * @return 按相似度降序排列的测试文档命中
     */
    @GetMapping("/test/search")
    @PreAuthorize("hasAnyRole('SYSTEM_ADMIN','GENERAL_MANAGER')")
    @AuditCoverageExempt("测试向量检索为只读诊断查询，不写入管理操作审计")
    public ApiResponse<AiVectorTestSearchResponse> searchTestVectorsByGet(
            @Valid @ModelAttribute AiVectorTestSearchRequest request) {
        return ApiResponse.success(aiVectorMenuService.searchTestVectors(request));
    }

    /**
     * 通过 GET 查询参数检索菜单语义候选，便于浏览器地址栏直接调用。
     *
     * <p>与 {@code POST /menu/search} 共用同一服务逻辑和只读语义，查询词、topK、
     * 相似度阈值及过滤条件均由查询参数绑定并沿用 DTO 校验；返回结果仍是语义候选，
     * 并带 {@code sourceType} / {@code snapshotAt} 契约字段，实时价格与可售状态需
     * 回查商品服务。</p>
     *
     * @param request 查询词、topK、相似度阈值与可选过滤条件（查询参数绑定）
     * @return 按相似度降序排列的菜品候选
     */
    @GetMapping("/menu/search")
    @AuditCoverageExempt("菜单语义检索为只读查询，不写入管理操作审计")
    public ApiResponse<AiVectorSearchResponse> searchMenuByGet(
            @Valid @ModelAttribute AiVectorSearchRequest request) {
        return ApiResponse.success(aiVectorMenuService.searchMenu(request));
    }

    /**
     * 清理测试入库写入的向量文档。
     *
     * <p>只删除来源类型为 {@code test_ingest} 的文档，不触碰真实菜单向量；删除顺序为
     * 先删 Milvus 向量、再删登记行。属于管理侧写操作，角色限制与测试入库保持一致，
     * 并进入管理审计通道。提供该入口后，诊断数据不必等下一次菜单同步顺带清理。</p>
     *
     * @return 实际删除的测试文档数量与耗时
     */
    @PostMapping("/test/cleanup")
    @PreAuthorize("hasAnyRole('SYSTEM_ADMIN','GENERAL_MANAGER')")
    @Audited(action = "AI_VECTOR_TEST_CLEANUP", targetType = "AI_VECTOR_TEST")
    public ApiResponse<AiVectorTestCleanupResponse> cleanupTestVectors() {
        return ApiResponse.success(aiVectorMenuService.cleanupTestDocuments());
    }

    /**
     * 通过 GET 查询参数清理测试向量，便于浏览器直接调用。
     *
     * <p>与 {@code POST /test/cleanup} 共用同一服务逻辑、角色限制与审计动作；查询串
     * 会进入浏览器历史和访问日志，仅用于本地联调。</p>
     *
     * @return 实际删除的测试文档数量与耗时
     */
    @GetMapping("/test/cleanup")
    @PreAuthorize("hasAnyRole('SYSTEM_ADMIN','GENERAL_MANAGER')")
    @Audited(action = "AI_VECTOR_TEST_CLEANUP", targetType = "AI_VECTOR_TEST")
    public ApiResponse<AiVectorTestCleanupResponse> cleanupTestVectorsByGet() {
        return ApiResponse.success(aiVectorMenuService.cleanupTestDocuments());
    }
}
