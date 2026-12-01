package com.hbue.ordering.file.config;

import jakarta.annotation.PostConstruct;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 文件类型策略配置。
 *
 * <p>把「允许哪些格式、多大、怎么下载」从代码常量搬到 {@code file.*} 配置，让放开新类型
 * 不再需要改逻辑。三层映射：{@code biz-types} 声明业务类型属于哪个组，{@code groups}
 * 声明组内规则，{@code upload-roles} 可选地限制哪些角色能传该组。</p>
 *
 * <p>关键约束：{@code bizType} 是客户端自我声明，分组只决定「能传什么格式、多大」，
 * 不决定「谁能传」。真正的权限边界在引用时由业务服务校验
 * {@code uploaderId + bizType + bizRef} 三元组。因此这里的角色配置只用于挡住
 * 「普通账号上传大体积文档」这类粗粒度风险，不能替代归属校验。</p>
 *
 * <p>启动时校验配置自洽性：缺省业务类型 {@code OTHER} 必须登记；业务类型必须指向存在的组；
 * 文档类组（{@code inline=false}）必须配置上传角色，否则等于给所有登录用户开放大文件入口。</p>
 *
 * @author order-system
 * @date 2026-12-01
 */
@Data
@Component
@ConfigurationProperties(prefix = "file")
public class FilePolicyProperties {

    /**
     * 缺省业务类型：上传时未指定 {@code bizType} 的回退值。
     *
     * <p>上传端与启动校验共用这一处常量，避免「留空落回 OTHER」与「OTHER 必须登记」
     * 各写一份字符串，改了一边忘了另一边。</p>
     */
    public static final String DEFAULT_BIZ_TYPE = "OTHER";

    /**
     * 类型组：组名 → 组内规则。
     */
    private Map<String, FileGroupPolicy> groups = new LinkedHashMap<>();

    /**
     * 业务类型 → 组名。
     */
    private Map<String, String> bizTypes = new LinkedHashMap<>();

    /**
     * 组名 → 允许上传的角色编码；未配置表示不限角色。
     */
    private Map<String, List<String>> uploadRoles = new LinkedHashMap<>();

    /**
     * 取业务类型所属的组名。
     *
     * @param bizType 业务类型
     * @return 组名；业务类型为空或未登记时返回 null
     */
    public String groupNameOf(String bizType) {
        // 空值与未登记类型都视为无组，由调用方拒绝。
        if (bizType == null || bizType.isBlank()) {
            return null;
        }
        return bizTypes.get(bizType);
    }

    /**
     * 取业务类型对应的类型组策略。
     *
     * @param bizType 业务类型
     * @return 组策略；业务类型未登记或组未定义时返回 null
     */
    public FileGroupPolicy policyOf(String bizType) {
        String group = groupNameOf(bizType);
        return group == null ? null : groups.get(group);
    }

    /**
     * 取类型组允许的上传角色。
     *
     * @param bizType 业务类型
     * @return 允许的角色编码列表；未配置时返回空列表
     */
    public List<String> uploadRolesOf(String bizType) {
        String group = groupNameOf(bizType);
        if (group == null) {
            return List.of();
        }
        List<String> roles = uploadRoles.get(group);
        return roles == null ? List.of() : roles;
    }

    /**
     * 判断给定角色能否上传该业务类型。
     *
     * <p>未配置上传角色表示不限角色；配置后要求至少命中一个，角色比较忽略大小写，
     * 避免 JWT 里的角色大小写与配置不一致而误拒。</p>
     *
     * @param bizType 业务类型
     * @param roles   当前用户的角色编码
     * @return 允许上传返回 true
     */
    public boolean allowsUpload(String bizType, List<String> roles) {
        List<String> allowed = uploadRolesOf(bizType);

        // 未配置角色限制时，任何登录用户都可以上传。
        if (allowed.isEmpty()) {
            return true;
        }

        // 配置了角色但没有角色声明，直接拒绝。
        if (roles == null || roles.isEmpty()) {
            return false;
        }

        // 逐个比较，命中一个即可。
        for (String role : roles) {
            if (role == null) {
                continue;
            }
            for (String candidate : allowed) {
                if (candidate != null && candidate.equalsIgnoreCase(role.trim())) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 启动时校验策略配置，避免错误配置拖到运行期才暴露。
     *
     * <p>检查项：至少配置一个组与一个业务类型；业务类型指向的组必须存在；
     * 组内扩展名不能为空、大小上限必须为正；不允许内联的组必须配置上传角色。</p>
     *
     * @throws IllegalStateException 配置不自洽时抛出，阻止服务带着错误策略启动
     */
    @PostConstruct
    public void validate() {
        // 组与业务类型是策略的最小集合，缺一不可。
        if (groups == null || groups.isEmpty()) {
            throw new IllegalStateException("文件类型组未配置：请检查 file.groups");
        }
        if (bizTypes == null || bizTypes.isEmpty()) {
            throw new IllegalStateException("业务类型映射未配置：请检查 file.biz-types");
        }

        // 缺省业务类型必须登记：bizType 留空时会回落到它。若配置里删掉 OTHER，
        // 请求会带着 null 策略走到大小校验，被兜底成 500「文件类型策略缺失」——
        // 客户端看到的是一句与自身无关的内核错误。宁可启动失败。
        if (!bizTypes.containsKey(DEFAULT_BIZ_TYPE)) {
            throw new IllegalStateException(
                    "缺省业务类型 " + DEFAULT_BIZ_TYPE + " 未登记：bizType 留空的上传无法处理，"
                            + "请在 file.biz-types 中登记它，或改为强制传 bizType");
        }

        // 组内规则必须可判定：有格式、有正数上限。
        for (Map.Entry<String, FileGroupPolicy> entry : groups.entrySet()) {
            String name = entry.getKey();
            FileGroupPolicy policy = entry.getValue();
            if (policy == null || policy.getExtensions() == null || policy.getExtensions().isEmpty()) {
                throw new IllegalStateException("文件类型组 " + name + " 未配置任何扩展名");
            }
            if (policy.getMaxSize() == null || policy.getMaxSize().toBytes() <= 0) {
                throw new IllegalStateException("文件类型组 " + name + " 的大小上限必须为正数");
            }
        }

        // 业务类型必须指向存在的组，否则上传时才报「不支持」会让人误以为代码问题。
        for (Map.Entry<String, String> entry : bizTypes.entrySet()) {
            String bizType = entry.getKey();
            String group = entry.getValue();
            if (group == null || !groups.containsKey(group)) {
                throw new IllegalStateException(
                        "业务类型 " + bizType + " 指向未定义的类型组：" + group);
            }
        }

        // 不允许内联的组承载的是可执行内容（如 PDF），必须限定上传角色。
        for (Map.Entry<String, FileGroupPolicy> entry : groups.entrySet()) {
            String name = entry.getKey();
            FileGroupPolicy policy = entry.getValue();
            if (policy != null && !policy.isInline()) {
                List<String> roles = uploadRoles == null ? null : uploadRoles.get(name);
                if (roles == null || roles.isEmpty()) {
                    throw new IllegalStateException(
                            "文件类型组 " + name + " 不允许内联打开，必须配置 file.upload-roles."
                                    + name + " 限制上传角色");
                }
            }
        }
    }
}
