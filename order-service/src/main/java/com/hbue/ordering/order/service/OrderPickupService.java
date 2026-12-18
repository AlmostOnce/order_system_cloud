package com.hbue.ordering.order.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.hbue.ordering.order.model.OrderDO;
import com.hbue.ordering.order.vo.PickupVerifyVO;

/**
 * 取餐码的生成与核销。
 *
 * <p>顾客侧只能读取自己订单的取餐码，服务端以 JWT 中的用户编号校验归属，越权与不存在统一返回 404；
 * 商家侧凭六位数字取餐码核销，先按操作者的窗口数据范围过滤，再以带原状态条件的 UPDATE 完成
 * "待取货 → 已完成"，并发重复核销只会有一次成功。</p>
 *
 * <p>核销失败会写审计日志但不在日志中记录取餐码明文，避免凭日志即可冒领。</p>
 *
 * <p>接口继承 {@link IService} 复用 MyBatis-Plus 的基础单表能力；业务规则仍由下列领域方法保证，
 * 调用方不要用通用 CRUD 绕过状态与权限判断。</p>
 *
 * @author order-system
 * @date 2026-10-18
 */
public interface OrderPickupService extends IService<OrderDO> {

    /**
     * 读取当前用户名下订单的取餐码，不存在时按需生成。
     *
     * @param userId  当前登录用户编号
     * @param orderId 订单主键
     * @return 六位数字取餐码
     */
    String getOwnPickupCode(Long userId, Long orderId);

    /**
     * 读取当前用户名下订单取餐码对应的二维码图片。
     *
     * <p>二维码内容就是 {@link #getOwnPickupCode(Long, Long)} 返回的六位取餐码，
     * 因此归属、状态与退款校验完全复用同一入口，不额外放宽二维码的可展示范围。</p>
     *
     * @param userId  当前登录用户编号
     * @param orderId 订单主键
     * @return PNG 的 Base64 字符串，不带 data URL 前缀
     */
    String getOwnPickupQrCode(Long userId, Long orderId);

    /**
     * 商家核销取餐码，把订单从待取货推进到已完成。
     *
     * <p>成功响应带回订单号与菜品快照，供交付时当场核对；失败一律按
     * "取餐码无效或订单不可核销"返回，不带任何明细，避免用错误响应泄露订单内容。</p>
     *
     * @param operatorId 核销操作者编号
     * @param pickupCode 六位数字取餐码
     * @return 核销结果，含订单号、状态与菜品明细
     */
    PickupVerifyVO verifyPickup(Long operatorId, String pickupCode);
}
