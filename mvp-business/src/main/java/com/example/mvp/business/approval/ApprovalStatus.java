package com.example.mvp.business.approval;

/**
 * ★ 站 59：<b>审批状态</b>（统一口径）。
 *
 * <p><b>为什么要统一</b>：各业务表的历史状态词不一样
 * （退款是 {@code APPLYING}、售后是 {@code PENDING_REVIEW}），
 * 而「队列里哪些是待审」「能不能批」这两件事<b>必须用同一套判断</b>，
 * 否则每接一个业务域就得重写一遍状态机。</p>
 *
 * <p><b>状态机</b>：只有 {@link #PENDING} 能被决定；
 * 已批准的不能再被驳回、已驳回的不能再被批准 —— <b>终态不可逆</b>。</p>
 */
public enum ApprovalStatus {

    /** 待人工复核（受理 ≠ 获批）。 */
    PENDING("待人工复核"),

    /** 复核通过（本平台仍不代为执行不可逆动作）。 */
    APPROVED("复核已通过"),

    /** 复核未通过。 */
    REJECTED("复核未通过");

    private final String label;

    ApprovalStatus(String label) {
        this.label = label;
    }

    /** 中文标签。 */
    public String label() {
        return label;
    }

    /** 是否是待审状态（只有待审能被决定）。 */
    public boolean isPending() {
        return this == PENDING;
    }

    /**
     * 状态机：能不能从当前状态走到目标状态。
     *
     * <p><b>只有待审能走</b>，且目标必须是「通过」或「驳回」——
     * 也就是说：<b>终态不可逆</b>，重复审批会被拒。</p>
     */
    public boolean canDecideTo(ApprovalStatus target) {
        return isPending() && (target == APPROVED || target == REJECTED);
    }
}
