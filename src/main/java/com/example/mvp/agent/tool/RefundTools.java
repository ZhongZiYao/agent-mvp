package com.example.mvp.agent.tool;

import com.example.mvp.dao.entity.RefundPO;
import com.example.mvp.exception.AbstractException;
import com.example.mvp.service.OrderService;
import com.example.mvp.service.RefundService;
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

    public RefundTools(OrderService orderService, RefundService refundService) {
        this.orderService = orderService;
        this.refundService = refundService;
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
                    + "到账时间一律以支付渠道实际处理为准，不要向用户承诺。")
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
                return describe(refund);
            }

            // 按订单号查：先确认订单归属（反枚举），再列退款单
            orderService.queryByOrderNo(safeOrderNo, userId);
            List<RefundPO> refunds = refundService.listByOrderNo(safeOrderNo, userId);
            if (refunds.isEmpty()) {
                return "订单 " + safeOrderNo + " 名下没有退款申请。"
                        + "如需申请退款，请联系人工客服协助办理。";
            }
            StringBuilder sb = new StringBuilder();
            sb.append("订单 ").append(safeOrderNo).append(" 名下共有 ")
                    .append(refunds.size()).append(" 笔退款申请：\n");
            for (RefundPO refund : refunds) {
                sb.append("- ").append(describe(refund)).append('\n');
            }
            return sb.toString().trim();
        } catch (AbstractException e) {
            return "查询失败：" + e.getMessage();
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
        return sb.toString();
    }
}
