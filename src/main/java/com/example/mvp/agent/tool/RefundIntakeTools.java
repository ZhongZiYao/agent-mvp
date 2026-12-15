package com.example.mvp.agent.tool;

import com.example.mvp.service.slotfilling.SlotFillingService;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;

/**
 * 退款信息收集（站 50，对齐 customer_work 的 {@code RefundIntakeTools}）。
 *
 * <p>它是「多轮任务态」的入口：进度落库，模型不靠对话历史记。</p>
 */
public class RefundIntakeTools {

    private final SlotFillingService slotFillingService;

    public RefundIntakeTools(SlotFillingService slotFillingService) {
        this.slotFillingService = slotFillingService;
    }

    @Tool(
            name = "collect_refund_info",
            description = "收集办理退款所需的信息（订单号、退款原因），逐轮推进。"
                    + "当用户表达退款意向但信息不全时调用，把用户这一轮的原话【原样】传入，不要改写。"
                    + "未收齐时，返回结果会告诉你还缺哪一项、该怎么问；收齐后会把订单号与原因交给你，"
                    + "接下来应调用 check_refund_eligibility，通过后再调用 submit_refund_request。"
                    + "⚠️ 本工具只收集信息，不会发起退款，也不会替你承诺可退。")
    public String collectRefundInfo(
            @ToolParam(name = "userText", description = "用户这一轮说的原话，原样传入，不要改写")
            String userText,
            RuntimeContext context) {

        if (slotFillingService == null) {
            return "当前未接入信息收集能力，无法收集退款信息。请转人工处理。";
        }
        String userId = context == null ? null : context.getUserId();
        String sessionId = context == null ? null : context.getSessionId();
        if (userId == null || userId.isBlank()) {
            return "无法确认当前用户身份，不能收集退款信息。请提示用户重新登录后再试。";
        }
        if (sessionId == null || sessionId.isBlank()) {
            return "缺少会话号，无法推进退款信息收集。请转人工处理。";
        }
        SlotFillingService.SlotFillingResult result = slotFillingService.submit(
                sessionId, userId, SlotFillingService.FORM_REFUND, userText);
        if (!result.complete()) {
            return "信息尚未收齐。请向用户追问：" + result.nextPrompt()
                    + "（已收集：" + result.values() + "）";
        }
        return "信息已收齐：" + result.values()
                + "。接下来请调用 check_refund_eligibility，通过后再调用 submit_refund_request。";
    }
}
