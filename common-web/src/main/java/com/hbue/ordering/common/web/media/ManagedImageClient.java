package com.hbue.ordering.common.web.media;

import org.springframework.stereotype.Component;

/**
 * 图片归属校验的兼容层：内部固定声明 {@link FileGroup#IMAGE}。
 *
 * <p>文件名与 {@code requireImageKey} 保留图片语义，是因为五个既有调用点（头像、商品图、
 * 门店图、评价图、工单图）都只收图片，改名对它们没有额外收益。真正通用的逻辑在
 * {@link ManagedFileClient}：需要文档或混合类型的场景直接用那个类，并用类型组参数表达
 * 「我接受什么」。</p>
 *
 * <p>这一层只做委托，不加任何判断，避免出现两套规则。</p>
 *
 * @author order-system
 * @date 2026-10-16
 */
@Component
public class ManagedImageClient {

    /**
     * 通用文件校验客户端。
     */
    private final ManagedFileClient files;

    /**
     * 创建图片校验客户端。
     *
     * @param files 通用文件校验客户端
     */
    public ManagedImageClient(ManagedFileClient files) {
        this.files = files;
    }

    /**
     * 更新场景下解析图片键：省略字段保留旧图，空串清除，未改变的引用不重复校验归属。
     *
     * @param requested 请求中的文件键；null 表示不修改
     * @param existing  当前已保存的文件键
     * @param operatorId 操作者用户 ID
     * @param bizType   业务类型
     * @param bizRef    关联业务主键
     * @return 最终应保存的文件键
     */
    public String resolveUpdateKey(String requested, String existing, Long operatorId, String bizType, Long bizRef) {
        return files.resolveUpdateKey(requested, existing, operatorId, bizType, bizRef, FileGroup.IMAGE);
    }

    /**
     * 校验文件存在、由当前操作者上传、业务归属一致，且属于图片组。
     *
     * @param fileKey    客户端提交的文件键
     * @param operatorId 操作者用户 ID
     * @param bizType    业务类型
     * @param bizRef     关联业务主键
     * @return 规整后的文件键
     */
    public String requireImageKey(String fileKey, Long operatorId, String bizType, Long bizRef) {
        return files.requireFileKey(fileKey, operatorId, bizType, bizRef, FileGroup.IMAGE);
    }
}
