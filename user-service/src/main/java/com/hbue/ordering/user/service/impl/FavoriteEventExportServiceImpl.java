package com.hbue.ordering.user.service.impl;

import com.hbue.ordering.common.core.error.CommonErrorCode;
import com.hbue.ordering.common.core.exception.BusinessException;
import com.hbue.ordering.user.mapper.FavoriteEventOutboxMapper;
import com.hbue.ordering.user.model.FavoriteEventExportRow;
import com.hbue.ordering.user.service.FavoriteEventExportService;
import com.hbue.ordering.user.vo.FavoriteEventExportPageVO;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

/**
 * 收藏事件发件箱历史回填导出实现。
 *
 * <p>在只读可重复读事务中读取固定上界内的一页事件，保证同一页数据来自一致快照。
 * 每页最多返回 500 条，多查一条判断是否还有下一页，避免一次性导出全部历史流水。</p>
 */
@Service
public class FavoriteEventExportServiceImpl implements FavoriteEventExportService {

    /**
     * 单页最大条数，控制内部导出的内存与响应体大小。
     */
    private static final int MAX_PAGE_SIZE = 500;

    /**
     * 收藏发件箱数据访问层；回填导出只读该表，不访问收藏关系或其他库。
     */
    private final FavoriteEventOutboxMapper mapper;

    /**
     * 注入发件箱 Mapper。
     *
     * @param mapper 收藏发件箱数据访问层
     */
    public FavoriteEventExportServiceImpl(FavoriteEventOutboxMapper mapper) {
        this.mapper = mapper;
    }

    /**
     * 读取一页历史收藏事件。
     *
     * <p>首屏未传 watermark 时在事务内读取当前最大编号作为本次回填扫描上界并返回；
     * 后续页必须原样传回该上界，防止回填期间新增事件导致范围漂移。
     * 参数非法直接返回 400，不猜测修复。</p>
     *
     * @param afterId   上一页末条编号，首屏传 0
     * @param watermark 首屏省略、后续原样传回的发件箱编号上界
     * @param limit     每页条数，范围 1 至 500
     * @return 固定上界内按编号递增的一页事件
     * @throws BusinessException 游标或页大小非法时抛出标准请求错误
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    @Override
    public FavoriteEventExportPageVO list(long afterId, Long watermark, int limit) {
        // 参数边界校验：游标非负、页大小有界、水位线必须覆盖当前游标。
        if (afterId < 0 || limit < 1 || limit > MAX_PAGE_SIZE
                || (watermark != null && (watermark < 0 || afterId > watermark))
                || (afterId > 0 && watermark == null)) {
            throw new BusinessException(CommonErrorCode.BAD_REQUEST, "收藏事件回填游标或页大小无效");
        }
        if (watermark == null) {
            // 首屏在同一事务内读取可见最大编号；空表为 0，返回空页且无下一页。
            watermark = mapper.selectMaxId();
        }
        // 多查一条判断 hasMore，探测行不返回给调用方。
        List<FavoriteEventExportRow> rows = mapper.selectExportPage(afterId, watermark, limit + 1);
        boolean hasMore = rows.size() > limit;
        int visible = Math.min(rows.size(), limit);
        List<FavoriteEventExportPageVO.Item> items = new ArrayList<>(visible);
        for (int index = 0; index < visible; index++) {
            FavoriteEventExportRow row = rows.get(index);
            items.add(new FavoriteEventExportPageVO.Item(row.getId(), row.getUserId(), row.getTargetType(),
                    row.getTargetId(), row.getActive(), row.getChangedAt()));
        }
        // 只有确认还有下一页时才返回游标，末页 nextCursor 为 null 便于回填方判断完成。
        Long nextCursor = hasMore ? rows.get(visible - 1).getId() : null;
        return new FavoriteEventExportPageVO(watermark, items, nextCursor, hasMore);
    }
}
