package com.example.mvp.agent.tool;

import com.example.mvp.dao.entity.RefundPO;
import com.example.mvp.exception.AbstractException;
import com.example.mvp.service.RefundEligibilityService;
import com.example.mvp.service.RefundRequestService;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;

import java.math.BigDecimal;

/**
 * 退款域的两个工具（站 50，对齐 customer_work 的 {@code AfterSalesTools}）。
 *
 * <p><b>调用顺序写进描述里</b>：{@code check_refund_eligibility} → {@code submit_refund_request}。
 * 但真正的闸在<b>代码</b>里（{@link RefundRequestService} 内部会再校验一次），
 * 模型跳步会被拒 —— 描述是给模型看的，代码才是约束。</p>
 */
public class RefundRequestTools {

    private final RefundEligibilityService eligibilityService;
    private final RefundRequestService refundRequestService;

    public RefundRequestTools(RefundEligibilityService eligibilityService,
                               RefundRequestService refundRequestService) {
        this.eligibilityService = eligibilityService;
        this.refundRequestService = refundRequestService;
    }

    @Tool(
            name = "check_refund_eligibility",
            description = "检查订单是否具备退款资格（只读，不会发起任何申请）。"
                    + "当用户问「我这个订单能不能退」「退款有什么条件」时调用；"
                    + "在登记退款申请之前也应先调用它。orderNo 形如 SO202611250001。"
                    + "⚠️ 本工具只做机械判定（订单归属、订单状态、七天时效、重复申请、金额上限），"
                    + "【不核实】购买时间的真实性，也不覆盖全部退款政策 —— 政策口径以知识库为准。"
                    + "返回 eligible=true/false 与原因；false 时不要向用户承诺可退。")
    public String checkRefundEligibility(
            @ToolParam(name = "orderNo", description = "订单号，形如 SO202611250001")
            String orderNo,
            RuntimeContext context) {

        String userId = context == null ? null : context.getUserId();
        if (userId == null || userId.isBlank()) {
            return "无法确认当前用户身份，暂不能判断退款资格。请提示用户重新登录后再试。";
        }
        if (eligibilityService == null) {
            return "当前未接入订单数据源，无法判断退款资格。请提示用户稍后再试，或转人工处理。";
        }
        try {
            String safeOrderNo = ToolParamValidator.requireOrderNo(orderNo);
            RefundEligibilityService.Eligibility result =
                    eligibilityService.evaluate(safeOrderNo, userId, null);
            if (result.eligible()) {
                // ⚠️ 金额必须写成「N.NN 元」：数字接地（FactGroundingMiddleware）靠这个形状认金额，
                //    少一个「元」就等于这笔真值学不到（静默失效，不报错）。
                return "该订单具备退款资格：订单 " + safeOrderNo + "，可退金额上限 " + result.refundableAmount() + " 元"
                        + "，退订截止 " + result.deadline()
                        + "（本判定只覆盖机械条件，具体政策以知识库为准）";
            }
            return "该订单当前不具备退款资格：" + result.message() + "（code=" + result.code() + "）";
        } catch (AbstractException e) {
            return "参数不合法：" + e.getMessage();
        }
    }

    @Tool(
            name = "submit_refund_request",
            description = "★ 当用户已明确要退款、且 check_refund_eligibility 已返回具备资格时，"
                    + "调用本工具登记退款申请（只写申请单，不执行支付）—— 受理不代表获批。"
                    + ""
                    + "orderNo 形如 SO202611250001；reason 写用户的退款原因；amount 可选，默认按订单全额。"
                    + "⚠️ 本工具【不执行退款、不承诺到账】：它只是把申请登记下来等待人工复核。"
                    + "申请被受理不代表退款获批，更不代表资金已到账 —— 向用户复述时必须说清这一点。"
                    + "⚠️ 订单号不属于当前用户、或该订单已有进行中的退款申请时，本工具会【拒绝登记】，"
                    + "此时应把拒绝原因如实转述，不要改写参数重试。")
    public String submitRefundRequest(
            @ToolParam(name = "orderNo", description = "订单号，形如 SO202611250001")
            String orderNo,
            @ToolParam(name = "reason", description = "退款原因（用户自己的说法，如「拍错了」「质量��题」）")
            String reason,
            @ToolParam(name = "amount", description = "退款金额，可选；不填表示按订单全额", required = false)
            BigDecimal amount,
            RuntimeContext context) {

        String userId = context == null ? null : context.getUserId();
        if (userId == null || userId.isBlank()) {
            return "无法确认当前用户身份，不能登记退款申请。请提示用户重新登录后再试。";
        }
        if (refundRequestService == null) {
            return "当前未接入退款数据源，无法登记退款申请。请提示用户稍后再试，或转人工处理。";
        }
        try {
            String safeOrderNo = ToolParamValidator.requireOrderNo(orderNo);
            RefundPO refund = refundRequestService.submit(safeOrderNo, userId, reason, amount);
            return "退款申请已登记：申请单号 " + refund.getRefundNo()
                    + "，订单 " + refund.getOrderNo() + "，金额 " + refund.getAmount()
                    + "，状态 " + refund.getStatus()
                    + "（等待人工复核；受理不代表获批，也不代表资金已到账）";
        } catch (AbstractException e) {
            return "未登记：" + e.getMessage();
        }
    }
}
