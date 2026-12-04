package com.hbue.ordering.user.service;

import com.hbue.ordering.user.vo.AccountImportResultVO;

/**
 * 账号批量导入业务服务。
 *
 * <p>只处理「更新已有账号的角色与状态」，不创建账号、不改数据范围。批量导入被拆成
 * 预览与执行两步：预览不写库，返回逐行匹配与校验结果；执行重新校验同一份内容后
 * 逐行提交，任一行存在校验错误时整份不执行。这样可以避免管理员在一份有问题的文件上
 * 得到「改了一半」的结果。</p>
 *
 * @author order-system
 * @date 2026-12-04
 */
public interface AccountBatchService {

    /**
     * 预览导入结果，不写库。
     *
     * @param operatorId 操作者用户 ID
     * @param csv        CSV 全文
     * @return 逐行匹配与校验结果
     */
    AccountImportResultVO preview(Long operatorId, String csv);

    /**
     * 执行导入。
     *
     * <p>先完整校验，存在错误行时抛出 400 且不修改任何账号；全部通过后按「先状态、
     * 后角色」逐行提交。并发导致某行在执行时被服务层拒绝的，只把该行标记为失败，
     * 其余行继续执行，最终结果逐行返回。</p>
     *
     * @param operatorId 操作者用户 ID
     * @param csv        CSV 全文
     * @return 逐行执行结果
     */
    AccountImportResultVO apply(Long operatorId, String csv);
}
