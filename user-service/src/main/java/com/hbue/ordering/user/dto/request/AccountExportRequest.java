package com.hbue.ordering.user.dto.request;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

/**
 * 按勾选账号导出数据的请求。
 *
 * <p>账号信息导出与余额流水导出共用本请求：两者的目标集合都是管理员在账号页
 * 勾选出来的账号，服务端只按 {@code userUuid} 解析，不接受内部主键。
 * 账号信息导出在未勾选时仍可退回按筛选条件导出，因此该请求只在勾选导出时使用；
 * 流水导出必须勾选，不能按筛选条件一次性导出全平台资金流水。</p>
 *
 * <p>上限 5000 个账号是账号信息导出的服务端上限，流水导出在此之上还有更小的
 * 账号数上限（见业务层），这里统一先挡住超长请求体，避免把校验压力留给数据库。</p>
 *
 * @author order-system
 * @date 2026-12-04
 */
@Data
public class AccountExportRequest {

    /**
     * 勾选账号的对外标识列表。
     *
     * <p>要求非空并逐个校验格式：列表元素使用与 JWT 身份相同的 36 位 UUID 形式，
     * 非法值在进入业务层前即按参数错误拒绝，不让乱码参与 IN 查询。</p>
     */
    @NotEmpty(message = "请选择要导出的账号")
    @Size(max = 5000, message = "单次最多导出 5000 个账号")
    private List<
            @Pattern(
                    regexp = "[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}",
                    message = "账号标识格式不正确"
            ) String> userUuids;
}
