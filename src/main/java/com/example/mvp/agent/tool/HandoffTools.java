package com.example.mvp.agent.tool;

import com.example.mvp.dao.entity.HandoffDO;
import com.example.mvp.service.HandoffService;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;

/**
 * 转人工（站 50，对齐 customer_work 的 {@code HumanHandoffTools}）。
 *
 * <p>它是「安全网」：任何一轮判断该交给人，就登记一张转人工工单并如实告知用户。</p>
 */
public class HandoffTools {

    private final HandoffService handoffService;

    public HandoffTools(HandoffService handoffService) {
        this.handoffService = handoffService;
    }

    @Tool(
            name = "transfer_to_human",
            description = "把当前会话转接给人工坐席（登记一张转人工工单）。"
                    + "当用户情绪激动、明确要求人工、涉及高风险或大额资金、或投诉升级时调用。"
                    + "reason 可选：EXPLICIT（明确要人工）/ EMOTION（情绪激动）/ HIGH_RISK（高风险或大额资金）"
                    + "/ COMPLAINT（投诉升级）/ UNRESOLVED（其他未解决的情况）。"
                    + "⚠️ 受理转人工不代表坐席已接入，也不代表问题已解决 —— 复述时不要承诺即时解决或给出到账时间。")
    public String transferToHuman(
            @ToolParam(name = "reason", description = "转人工原因：EXPLICIT / EMOTION / HIGH_RISK / COMPLAINT / UNRESOLVED", required = false)
            String reason,
            @ToolParam(name = "detail", description = "补充说明（用户诉求摘要），可空", required = false)
            String detail,
            RuntimeContext context) {

        String userId = context == null ? null : context.getUserId();
        String sessionId = context == null ? null : context.getSessionId();
        if (userId == null || userId.isBlank()) {
            return "无法确认当前用户身份，不能登记转人工。请提示用户重新登录后再试。";
        }
        if (handoffService == null) {
            return "当前未接入转人工能力，无法登记。请提示用户稍后再试。";
        }
        HandoffDO handoff = handoffService.create(sessionId, userId, reason, detail);
        return "已为你转接人工坐席，工单号 " + handoff.getHandoffNo()
                + "，状态 " + handoff.getStatus()
                + "（已转出等待坐席接入；受理不代表坐席已在线，也不代表问题已解决）";
    }
}
