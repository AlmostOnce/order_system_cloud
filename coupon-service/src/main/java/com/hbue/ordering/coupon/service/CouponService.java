package com.hbue.ordering.coupon.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.hbue.ordering.coupon.model.CouponTemplateDO;
import com.hbue.ordering.coupon.api.dto.CouponLockRequest;
import com.hbue.ordering.coupon.api.dto.CouponPaidEvent;
import com.hbue.ordering.coupon.api.vo.CouponLockVO;
import com.hbue.ordering.coupon.dto.CouponTemplateCreateRequest;
import com.hbue.ordering.coupon.vo.CouponTemplateVO;
import com.hbue.ordering.coupon.vo.UserCouponVO;

import java.util.List;

/**
 * 优惠券业务边界，聚合学生领取、管理状态变更和订单内部生命周期操作。
 *
 * <p>接口继承 {@link IService} 复用 MyBatis-Plus 的基础单表能力；业务规则仍由下列领域方法保证，
 * 调用方不要用通用 CRUD 绕过状态与权限判断。</p>
 */
public interface CouponService extends IService<CouponTemplateDO> {
    /**
     * 查询当前处于领取时段且仍有库存的模板。
     */
    List<CouponTemplateVO> listClaimable();

    /**
     * 为当前学生领取一张券；库存、每人限制和持券写入处于同一数据库事务。
     */
    UserCouponVO claim(Long userId, Long templateId);

    /**
     * 查询本人券；传入状态时按有限状态值过滤。
     */
    List<UserCouponVO> listMine(Long userId, String status);

    /**
     * 查询平台券管理清单，结果有硬上限以控制数据库读取量。
     */
    List<CouponTemplateVO> listAdminTemplates(Long operatorId);

    /**
     * 创建未发布的平台预算满减券模板。
     */
    CouponTemplateVO createTemplate(Long operatorId, CouponTemplateCreateRequest request);

    /**
     * 修改草稿模板的展示与规则配置。
     *
     * <p>只有 DRAFT 状态允许修改；发布后模板已有固定的领取与成本口径，
     * 改动面额或门槛会让已发放的券与新规则不一致，因此必须先停止使用再重建。</p>
     *
     * @param operatorId 总经理用户编号
     * @param templateId 模板编号
     * @param request    新的标题、金额、数量、时间窗与适用范围
     * @return 修改后的模板视图
     */
    CouponTemplateVO updateTemplate(Long operatorId, Long templateId, CouponTemplateCreateRequest request);

    /**
     * 删除草稿或从未被领取的已停止模板。
     *
     * <p>存在用户领取记录时禁止删除：用户券与使用流水仍引用该模板，
     * 物理删除会让持券与核销失去来源。</p>
     *
     * @param operatorId 总经理用户编号
     * @param templateId 模板编号
     */
    void deleteTemplate(Long operatorId, Long templateId);

    /**
     * 发布已创建模板；领取时间到达后学生即可看到并领取。
     */
    void publishTemplate(Long operatorId, Long templateId);

    /**
     * 停止新增领取，已领取券仍可在原有效期内使用。
     */
    void stopClaims(Long operatorId, Long templateId);

    /**
     * 停止新锁券，并撤销尚未锁定的用户券。
     */
    void stopUse(Long operatorId, Long templateId);

    /**
     * 在订单全局事务内校验并锁定用户券。
     */
    CouponLockVO lock(CouponLockRequest request);

    /**
     * 仅释放关联到订单的锁定券；重复调用是安全空操作。
     */
    void release(String orderNo);

    /**
     * 消费支付成功事件并幂等地核销对应锁定券。
     */
    void markUsed(CouponPaidEvent event);
}
