package com.hbue.ordering.ai.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.hbue.ordering.ai.dto.AiFeedbackSubmitRequest;
import com.hbue.ordering.ai.dto.AiFeedbackSummaryResponse;
import com.hbue.ordering.ai.dto.AiFeedbackVO;
import com.hbue.ordering.ai.model.AiFeedbackDO;

/**
 * AI 回答反馈服务。
 *
 * <p>提供两类能力：用户对本人成功调用提交赞/踩反馈（同一调用重复提交幂等覆盖），
 * 以及管理端按场景、模型与时间窗查询负面率与高频原因分布。</p>
 *
 * @author order-system
 * @date 2026-12-21
 */
public interface AiFeedbackService extends IService<AiFeedbackDO> {

    /**
     * 以当前登录用户身份提交或更新某次 AI 回答的反馈。
     *
     * @param userId  当前用户内部编号（取自 JWT）
     * @param request 反馈请求体
     * @return 最新保存的反馈记录
     */
    AiFeedbackVO submit(long userId, AiFeedbackSubmitRequest request);

    /**
     * 汇总指定时间窗内的反馈质量数据（管理端专用）。
     *
     * @param days      最近天数（默认 7，允许 1~90）
     * @param sceneCode 可选场景编码筛选
     * @return 反馈汇总与原因分布
     */
    AiFeedbackSummaryResponse summarize(Integer days, String sceneCode);
}
