package com.hbue.ordering.ai.service;

import com.hbue.ordering.ai.dto.AiMenuCard;
import java.util.List;

/** 对对话候选进行商品实时回查，只返回当前可展示的导航卡片。 */
public interface AiMenuCardResolver {
    /**
     * 回查并覆盖快照字段，单条失败不影响其它卡片及正文。
     * @param candidates 工具收集的候选，可为空
     * @return 按候选顺序排列的可用卡片，始终非空
     */
    List<AiMenuCard> resolve(List<AiMenuCard> candidates);
}
