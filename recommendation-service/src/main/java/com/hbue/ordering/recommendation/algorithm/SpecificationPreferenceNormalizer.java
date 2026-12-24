package com.hbue.ordering.recommendation.algorithm;

import com.hbue.ordering.product.api.support.TasteTagVocabulary;

/**
 * 仅把明确口味组与明确选项别名规范到跨菜品标签，未知商家文字不作猜测。
 *
 * <p>自 S1 起受控词表与归一化规则统一放在 {@link TasteTagVocabulary}，
 * 搜索、AI 查询理解与商品快照共用同一份白名单；本类保留原有方法签名，
 * 继续作为推荐画像调用方的稳定入口，行为与历史版本完全一致。</p>
 */
public class SpecificationPreferenceNormalizer {

    /**
     * 依据组名先确定语义，再匹配有限的受控别名；口味组里的“微辣”仍映射辣度，
     * 未收录的组名或选项一律忽略，避免把两个商家偶然同名的自由文本解释成相同偏好。
     *
     * @param groupName  规格组名称
     * @param optionName 规格选项名称
     * @return 受控口味编码；无法确定时返回 {@code null}
     */
    public String normalize(String groupName, String optionName) {
        return TasteTagVocabulary.normalize(groupName, optionName);
    }
}
