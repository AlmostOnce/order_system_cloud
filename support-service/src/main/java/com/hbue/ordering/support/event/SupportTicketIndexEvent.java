package com.hbue.ordering.support.event;

/**
 * 工单内容变更事件：提示监听器在事务提交后异步刷新该工单的向量索引。
 *
 * <p>只携带公开工单 UUID，不携带正文快照；监听器执行时从数据库重读最新已提交内容，
 * 避免并发补充说明时按旧快照向量化。</p>
 *
 * @param ticketId 工单公开 UUID
 */
public record SupportTicketIndexEvent(String ticketId) {
}
