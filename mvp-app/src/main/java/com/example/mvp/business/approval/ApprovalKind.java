package com.example.mvp.business.approval;

/**
 * ★ 站 59：<b>审批对象的种类</b>。
 *
 * <p><b>什么算「审批」</b>：用户提交了一个<b>要执行某个动作</b>的申请，
 * 而这个动作必须由人点头才算数 —— 退款、售后退货/换货。</p>
 *
 * <p><b>什么不算</b>（刻意排除，边界写在代码里而不是口头约定）：</p>
 * <ul>
 *   <li><b>投诉</b>（{@code cs_complaint}）：要处理的是<b>一个问题</b>（受理 → 处理 → 结案），
 *       不是「批准某个动作」⇒ 属于工单流程，不是审批；</li>
 *   <li><b>转人工</b>（{@code cs_handoff}）：要的是<b>坐席接单</b>（接单 → 处理），
 *       也不是「批准」；</li>
 *   <li><b>发票</b>（{@code cs_invoice_request}）：表存在，但<b>既无工具也无服务</b>
 *       ⇒ 没有申请入口，进了队列也是空的 ⇒ 等它有工具了再接。</li>
 * </ul>
 */
public enum ApprovalKind {

    /** 退款申请（{@code cs_refund}）。 */
    REFUND("退款申请"),

    /** 售后申请：退货 / 换货（{@code cs_after_sale_request}）。 */
    AFTER_SALE("售后申请"),

    /**
     * ★ 站 66：发票申请（{@code cs_invoice_request}）。
     *
     * <p>站 59 的勘误里写着「发票其实有工具与服务，缺的是<b>进队列</b>这一步」——
     * 这一站补的就是它 ⇒ 退款 / 售后 / 发票三条线的审批口径从此一致。</p>
     */
    INVOICE("发票申请");

    private final String label;

    ApprovalKind(String label) {
        this.label = label;
    }

    /** 中文标签（给队列与审计看）。 */
    public String label() {
        return label;
    }
}
