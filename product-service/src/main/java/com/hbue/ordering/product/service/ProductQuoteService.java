package com.hbue.ordering.product.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.hbue.ordering.product.model.ProductDO;
import com.hbue.ordering.product.api.dto.ProductQuoteDiagnosticRequest;
import com.hbue.ordering.product.api.dto.ProductQuoteDiagnosticResponse;
import com.hbue.ordering.product.api.dto.ProductQuoteRequest;
import com.hbue.ordering.product.api.dto.ProductQuoteResponse;

/**
 * 商品核价服务契约。
 *
 * <p>仅供后端服务在订单创建前核验商品事实，不能把客户端提交价格作为可信输入；
 * 实现应以商品服务数据库中的窗口、售卖、分类和启用规格为准。</p>
 *
 * <p>接口继承 {@link IService} 复用 MyBatis-Plus 的基础单表能力；业务规则仍由下列领域方法保证，
 * 调用方不要用通用 CRUD 绕过状态与权限判断。</p>
 *
 * @author order-system
 * @date 2026-09-28
 */
public interface ProductQuoteService extends IService<ProductDO> {

    /**
     * 查询启用窗口内可售菜品的当前价格。
     *
     * @param request 窗口及菜品选项行，兼容旧无规格菜品ID列表
     * @return 窗口状态与按商品ID和选择键区分的权威价格；规格无效整体拒绝
     * @throws com.hbue.ordering.common.core.exception.BusinessException 请求参数无效时抛出
     */
    ProductQuoteResponse quote(ProductQuoteRequest request);

    /**
     * 宽松批量核价：逐行给出可售结论，不因单行非法整批拒绝。
     *
     * <p>使用边界：只服务于"需要逐项失败原因"的场景（如再来一单把历史订单还原为购物车条目）。
     * 下单链路必须继续使用 {@link #quote(ProductQuoteRequest)}——它用 400 拒绝非法规格，
     * 是订单正确性的组成部分。两者共用同一套商品库与规格判定，宽松只改变聚合方式。</p>
     *
     * <p>失败行为：请求结构非法（窗口为空、行数为零或超过 100）抛业务异常；
     * 单行的商品不存在、已下架、分类停用、规格非法一律作为该行结论返回，不影响其他行。
     * 依赖读取异常（数据库不可用等）照常抛出，不伪装成"全部不可售"。</p>
     *
     * @param request 窗口及逐行菜品选项
     * @return 窗口状态与逐行结论，顺序与请求一致
     * @throws com.hbue.ordering.common.core.exception.BusinessException 请求结构非法时抛出
     */
    ProductQuoteDiagnosticResponse diagnose(ProductQuoteDiagnosticRequest request);
}
