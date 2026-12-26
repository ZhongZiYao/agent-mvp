package com.example.mvp.agent.tool;

import com.example.mvp.business.entity.RefundPO;
import com.example.mvp.core.exception.AbstractException;
import com.example.mvp.business.invoice.InvoiceService;
import com.example.mvp.business.order.OrderService;
import com.example.mvp.business.refund.RefundService;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;

import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * ★ 站 14：<b>退款</b>工具 —— 只读：查退款申请的当前进度。
 *
 * <p><b>本工具不能发起退款</b>：站 14 拍板的口径是「写操作只登记不执行」，
 * 而「登记」能力留到批次 B。所以本工具的描述里<b>明确写着只读</b> ——
 * 不写清楚，模型会以为它能办退款，然后对着用户承诺「已为您提交」。</p>
 *
 * <p><b>⚠️ 状态语义</b>：申请中 ≠ 审核通过 ≠ 资金已退。
 * 描述与返回都不得把「审核通过」说成「已退款」，也不得承诺到账时间。</p>
 */
public class RefundTools {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final OrderService orderService;
    private final RefundService refundService;
    /**
     * ★ 站 66：发票服务（可选）。
     *
     * <p>用户问「我的发票批了吗」时，模型可能选<b>这个</b>工具（订单号是它给的）
     * ⇒ 发票申请的状态也必须在这里能看到
     * ⇒ 站 60 的「模型选哪个查询工具都拿得到」原则，三条线一致。</p>
     */
    private final InvoiceService invoiceService;

    /**
     * ★ 站 60：售后申请查询（<b>可选</b>；没有就不带这段）。
     *
     * <p><b>为什么退款查询要带上售后申请</b>：真机上模型被问
     * 「订单 X 的**退货申请**批了吗」时，选的是 <b>退款查询</b>工具
     * （「退货」在客服语境里常被当成退款）⇒ 只查退款表就答「查不到」，
     * 而库里明明有那条退货申请 ⇒ <b>幻觉</b>。
     * <br>⇒ 让退款/退货/换货这几个词在<b>任一条查询路径</b>上都能拿到全部申请，
     * 就不依赖模型选对工具。</p>
     */
    private com.example.mvp.business.aftersale.AfterSaleService afterSaleService;

    /** 装配用：注入售后申请查询（可选）。 */
    public void setAfterSaleService(com.example.mvp.business.aftersale.AfterSaleService afterSaleService) {
        this.afterSaleService = afterSaleService;
    }

    public RefundTools(OrderService orderService, RefundService refundService) {
        this(orderService, refundService, null);
    }

    /**
     * ★ 站 66：带发票服务的构造器。
     *
     * <p>保留两参构造器 ⇒ 十几处直接 {@code new RefundTools(...)} 的测试不用改
     * （站 7 记过的反面教材：改一处、动全身）。</p>
     */
    public RefundTools(OrderService orderService, RefundService refundService, InvoiceService invoiceService) {
        this.orderService = orderService;
        this.refundService = refundService;
        this.invoiceService = invoiceService;
    }

    /**
     * 查退款进度。
     *
     * @param orderNo  订单号（可空，与 refundNo 二选一）
     * @param refundNo 退款单号（可空，与 orderNo 二选一）
     * @param context  运行时上下文（框架注入）
     * @return 退款状态描述
     */
    @Tool(
            name = "query_refund_status",
            description = "查询退款申请的当前进度（只读）。"
                    + "当用户问「我的退款到哪一步了」「退款审核好了吗」「退到哪了」时调用。"
                    + "orderNo（订单号，形如 SO202611250001）与 refundNo（退款单号，形如 RF202611250001）至少给一个；"
                    + "两个都给时以 refundNo 为准。"
                    + "⚠️ 本工具只能查，不能发起退款；「申请中」不等于「已通过」，「审核通过」也不等于「资金已到账」，"
                    + "到账时间一律以支付渠道实际处理为准，不要向用户承诺。"
                    + "★ 站 66：本工具的输出里还包含该订单的【售后申请】与【发票申请】状态 —— "
                    + "用户问「退货批了吗」「发票批了吗」时用同一个订单号查即可。")
    public String queryRefundStatus(
            @ToolParam(name = "orderNo", description = "订单号，形如 SO202611250001；与 refundNo 二选一", required = false)
            String orderNo,
            @ToolParam(name = "refundNo", description = "退款单号，形如 RF202611250001；与 orderNo 二选一", required = false)
            String refundNo,
            RuntimeContext context) {

        String safeRefundNo = refundNo == null || refundNo.isBlank() ? null : refundNo.trim();
        String safeOrderNo = orderNo == null || orderNo.isBlank() ? null : orderNo.trim();

        // 「二选一必填」框架表达不了（schema 只有 required 列表）⇒ 只能在这一层硬校验
        if (safeRefundNo == null && safeOrderNo == null) {
            return "参数不合法：orderNo 与 refundNo 至少要提供一个"
                    + "（订单号形如 SO202611250001，退款单号形如 RF202611250001）";
        }
        try {
            if (safeRefundNo != null) {
                safeRefundNo = ToolParamValidator.requireRefundNo(safeRefundNo);
            } else {
                safeOrderNo = ToolParamValidator.requireOrderNo(safeOrderNo);
            }
        } catch (AbstractException e) {
            return "参数不合法：" + e.getMessage();
        }

        if (refundService == null || orderService == null) {
            return "当前未接入退款数据源，无法查询真实进度。请提示用户稍后再试，或联系人工处理。";
        }

        String userId = context == null ? null : context.getUserId();
        if (userId == null || userId.isBlank()) {
            return "无法确认当前用户身份，暂不能查询退款。请提示用户重新登录后再试。";
        }

        try {
            if (safeRefundNo != null) {
                RefundPO refund = refundService.queryByRefundNo(safeRefundNo, userId);
                StringBuilder sb = new StringBuilder(describe(refund));
                // ★ 站 60：顺带带上这笔订单上的售后申请（退货/换货）
                appendAfterSaleRequests(sb, refund.getOrderNo(), userId);
                return sb.toString();
            }

            // 按订单号查：先确认订单归属（反枚举），再列退款单
            orderService.queryByOrderNo(safeOrderNo, userId);
            List<RefundPO> refunds = refundService.listByOrderNo(safeOrderNo, userId);
            if (refunds.isEmpty()) {
                StringBuilder sb = new StringBuilder();
                sb.append("订单 ").append(safeOrderNo).append(" 名下没有退款申请。");
                // ★ 站 60：没有退款申请，【但可能有退货 / 换货申请】—— 同样要带出来，
                //   否则模型会把「有退货申请」说成「查不到任何申请」（真机 ③ 就死在这条提前返回上）。
                appendAfterSaleRequests(sb, safeOrderNo, userId);
                appendInvoiceRequests(sb, safeOrderNo, userId);
                sb.append("如需申请退款，请联系人工客服协助办理。");
                return sb.toString();
            }
            StringBuilder sb = new StringBuilder();
            sb.append("订单 ").append(safeOrderNo).append(" 名下共有 ")
                    .append(refunds.size()).append(" 笔退款申请：\n");
            for (RefundPO refund : refunds) {
                sb.append("- ").append(describe(refund)).append('\n');
            }
            // ★ 站 60：顺带带上该订单上的售后申请（退货/换货）—— 模型选哪个查询工具都拿得到
            appendAfterSaleRequests(sb, safeOrderNo, userId);
            // ★ 站 66：发票申请也带上一份（口径同上：三条线，用户问哪条都查得到）
            appendInvoiceRequests(sb, safeOrderNo, userId);
            return sb.toString().trim();
        } catch (AbstractException e) {
            return "查询失败：" + e.getMessage();
        }
    }

    /**
     * ★ 站 60：把该订单的售后申请（退货 / 换货）状态接在退款信息后面。
     *
     * <p>没有申请 ⇒ <b>什么都不加</b>（不写「暂无申请」——
     * 那会让模型把「没查到」说成「确定没有」）。</p>
     */
    private void appendAfterSaleRequests(StringBuilder sb, String orderNo, String userId) {
        if (afterSaleService == null || orderNo == null || orderNo.isBlank()) {
            return;
        }
        try {
            java.util.List<com.example.mvp.business.entity.AfterSaleRequestDO> requests =
                    afterSaleService.listByOrder(orderNo, userId);
            if (requests == null || requests.isEmpty()) {
                return;
            }
            sb.append("\n该订单另有售后申请 ").append(requests.size()).append(" 笔：");
            for (int i = 0; i < requests.size(); i++) {
                if (i > 0) {
                    sb.append('、');
                }
                sb.append(afterSaleService.describeRequest(requests.get(i)));
            }
        } catch (RuntimeException e) {
            // 查不到售后申请不该让「退款进度」整个查不出来 ⇒ 降级为不追加
        }
    }

    /**
     * ★ 站 66：把该订单的<b>发票申请</b>状态接在后面。
     *
     * <p>没有申请 ⇒ <b>什么都不加</b>（不写「暂无申请」——
     * 那会让模型把「没查到」说成「确定没有」；这是站 60 就定下的口径）。</p>
     */
    private void appendInvoiceRequests(StringBuilder sb, String orderNo, String userId) {
        if (invoiceService == null || orderNo == null || orderNo.isBlank()) {
            return;
        }
        try {
            java.util.List<com.example.mvp.business.entity.InvoiceRequestDO> requests =
                    invoiceService.listByOrder(orderNo, userId);
            if (requests == null || requests.isEmpty()) {
                return;
            }
            sb.append("\n该订单另有发票申请 ").append(requests.size()).append(" 笔：");
            for (int i = 0; i < requests.size(); i++) {
                if (i > 0) {
                    sb.append('、');
                }
                sb.append(invoiceService.describeRequest(requests.get(i)));
            }
        } catch (RuntimeException e) {
            // 查不到发票申请不该让「退款进度」整个查不出来 ⇒ 降级为不追加
        }
    }

    /** 一笔退款单的人话描述（不含任何承诺）。 */
    private String describe(RefundPO refund) {
        StringBuilder sb = new StringBuilder();
        sb.append("退款单 ").append(refund.getRefundNo())
                .append("（订单 ").append(refund.getOrderNo()).append("）")
                .append(" 状态：").append(refundService.describeStatus(refund));
        if (refund.getAmount() != null) {
            sb.append("；退款金额：").append(refund.getAmount()).append(" 元");
        }
        if (refund.getReason() != null && !refund.getReason().isBlank()) {
            sb.append("；原因：").append(refund.getReason());
        }
        if (refund.getCreateTime() != null) {
            sb.append("；申请时间：").append(refund.getCreateTime().format(TIME));
        }
        // ★ 站 60：复核意见 / 驳回理由也要给用户看 —— 用户被驳回时最想知道「为什么」
        if (refund.getApproveTime() != null) {
            sb.append("；复核时间：").append(refund.getApproveTime().format(TIME));
        }
        if (refund.getApproveNote() != null && !refund.getApproveNote().isBlank()) {
            sb.append("；复核意见：").append(refund.getApproveNote());
        }
        return sb.toString();
    }
}
