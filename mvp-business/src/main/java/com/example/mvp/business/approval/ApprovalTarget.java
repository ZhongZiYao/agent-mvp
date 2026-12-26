package com.example.mvp.business.approval;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * ★ 站 59：<b>一个业务域的审批适配口</b>。
 *
 * <p>统一服务只管「状态机 + 审计 + 跨域汇总」，<b>怎么读、怎么写</b>交给各域自己实现 ——
 * 表不同、状态词不同、标识不同（退款有单号、售后只有行 id）。</p>
 *
 * <p><b>⚠️ 水平越权口径</b>：{@link #find(String, String)} 的 {@code userId} 非空时
 * <b>只允许查本人的</b>；{@link #listPending(int)} 是<b>人审视野</b>（跨用户），
 * 只能被管理员接口调用。</p>
 */
public interface ApprovalTarget {

    /** 这一域是哪一类。 */
    ApprovalKind kind();

    /** 待审列表（人审视野：跨用户；只被管理员接口调用）。 */
    List<ApprovalItem> listPending(int limit);

    /**
     * 查一行。
     *
     * @param id     行主键
     * @param userId 申请人；<b>非空时只允许查本人的</b>（水平越权口径）
     */
    Optional<ApprovalItem> find(Long id, String userId);

    /**
     * 状态流转 —— <b>CAS</b>：只有「还处于待审」的那一行能被改。
     *
     * @param id       行主键
     * @param userId   申请人（写入条件之一：防止改到别人的行）
     * @param expected 期望的当前状态（CAS 条件）
     * @param target   目标状态
     * @param operator 审批人
     * @param note     审批意见 / 驳回理由
     * @param at       决定时间
     * @return true = 这一行被成功流转（false = 已被别人处理过 / 状态不符）
     */
    boolean decide(Long id, String userId, ApprovalStatus expected, ApprovalStatus target,
                   String operator, String note, LocalDateTime at);
}
