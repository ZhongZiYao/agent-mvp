package com.example.mvp.agent.tool;

import com.example.mvp.core.exception.AbstractException;
import com.example.mvp.business.refund.RefundEligibilityService;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;

/**
 * ★ 站 77：<b>只读的退款资格判断</b>（专家专用）。
 *
 * <h3>★ 为什么单独拆一个类</h3>
 * <p>{@link RefundRequestTools} 里同时有<b>只读</b>的资格判断与<b>有副作用</b>的登记
 * （{@code submit_refund_request}）⇒ 而框架的工具注册是<b>对象级</b>的
 * （{@code registerTool(Object)} 会把这个对象上<b>所有</b> {@code @Tool} 方法都注册进去）
 * ⇒ 专家若持有 {@code RefundRequestTools}，它就<b>顺手拿到了登记工具</b>
 * ⇒ 「专家不能替用户做动作」这条结构性保证就破了。
 *
 * <p><b>★ 这条是单测抓出来的</b>（站77-08）：
 * 原以为「只给只读工具」即可，断言一写就红 —— 工具名集合里赫然有 {@code submit_refund_request}。</p>
 *
 * <p>⇒ 解法：把<b>只读</b>的那半拆成本类（专家专用），
 * 主 Agent 继续用 {@link RefundRequestTools}（含登记）⇒
 * 两边各自注册自己那一份，工具名相同但 toolkit 不同 ⇒ 无冲突。</p>
 *
 * <p>★ 输出文案由 {@link #describe} <b>静态方法</b>统一生成 ⇒ 两边不会漂。</p>
 */
public class RefundEligibilityTools {

    private final RefundEligibilityService eligibilityService;

    public RefundEligibilityTools(RefundEligibilityService eligibilityService) {
        this.eligibilityService = eligibilityService;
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
            return describe(result, safeOrderNo);
        } catch (AbstractException e) {
            return "参数不合法：" + e.getMessage();
        }
    }

    /**
     * ★ 输出文案的<b>单一真相</b>（本类与 {@link RefundRequestTools} 共用）。
     *
     * <p>⚠️ 金额必须写成「N.NN 元」：数字接地（{@code FactGroundingMiddleware}）靠这个形状认金额，
     * 少一个「元」就等于这笔真值学不到（<b>静默失效，不报错</b>）。</p>
     */
    public static String describe(RefundEligibilityService.Eligibility result, String safeOrderNo) {
        if (result == null) {
            return "无法判断退款资格（未接入数据源）。";
        }
        if (result.eligible()) {
            return "该订单具备退款资格：订单 " + safeOrderNo + "，可退金额上限 " + result.refundableAmount() + " 元"
                    + "，退订截止 " + result.deadline()
                    + "（本判定只覆盖机械条件，具体政策以知识库为准）";
        }
        return "该订单当前不具备退款资格：" + result.message() + "（code=" + result.code() + "）";
    }
}
