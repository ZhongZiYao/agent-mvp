package com.example.mvp.business.approval;

import java.time.LocalDateTime;

/**
 * ★ 站 59：<b>一条审批（跨业务域的统一视图）</b>。
 *
 * <p>各业务表的列不一样（退款有金额、售后有换货规格），
 * 但「谁能审、审什么、现在什么状态」这几件事是一样的 ⇒ 抽成一个统一视图，
 * 队列与决策接口就不必按业务域分叉。</p>
 *
 * @param kind        业务域
 * @param id          行主键（人审侧用；用户侧用业务单号）
 * @param businessNo  业务单号（退款单号 / 售后单号；没有则空）
 * @param orderNo     关联订单号
 * @param userId      申请人
 * @param summary     一句话摘要（给队列看的）
 * @param createTime  申请时间（<b>队列按它倒序</b>：人审要先看新申请）
 * @param status      审批状态
 * @param approver    审批人（待审时为空）
 * @param approveTime 审批时间（待审时为空）
 * @param note        审批意见 / 驳回理由
 */
public record ApprovalItem(ApprovalKind kind,
                           Long id,
                           String businessNo,
                           String orderNo,
                           String userId,
                           String summary,
                           LocalDateTime createTime,
                           ApprovalStatus status,
                           String approver,
                           LocalDateTime approveTime,
                           String note) {
}
