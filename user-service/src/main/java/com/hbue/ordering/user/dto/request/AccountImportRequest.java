package com.hbue.ordering.user.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * 账号批量导入请求。
 *
 * <p>CSV 由前端以文本形式提交，而不是 multipart 文件：导入内容很小（上限 500 行），
 * 文本更便于前端先做编码识别（UTF-8 失败时回退 GBK），也避免额外配置文件上传限制。
 * 真正的行数与格式校验在服务端重新执行，不信任前端预检结果。</p>
 *
 * <p>长度上限 256000 字符，按 500 行、每行约 500 字符估算并留出余量；超出按参数错误
 * 拒绝，防止用超长文本消耗解析与内存。</p>
 *
 * @author order-system
 * @date 2026-12-04
 */
@Data
public class AccountImportRequest {

    /**
     * CSV 全文，必须包含表头。
     */
    @NotBlank(message = "CSV 内容不能为空")
    @Size(max = 256000, message = "CSV 内容过长")
    private String csv;
}
