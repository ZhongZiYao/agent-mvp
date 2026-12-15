package com.example.mvp.agent.middleware;

import com.example.mvp.config.GuardProperties;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.TextBlockEndEvent;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.middleware.ReasoningInput;
import io.agentscope.core.model.ToolSchema;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 57：<b>模型→用户侧的自我纠错</b>（完成态断言拦截）。
 *
 * <p>每个用例钉一个失效模式：无据断言要拦、有据转述要放行、
 * 「已登记」不能误判（本平台的写工具就是登记）、流式补在块结束之前、两条出口口径一致。</p>
 */
class SelfCorrectionMiddlewareTest {

    /** 订单状态工具的真实输出（照抄 {@code OrderService#describeStatus}）。 */
    private static final String ORDER_PAID = "订单 SO2026120894433702：当前状态：已付款，等待仓库发货；商品：无线鼠标；金额：89.50 元";
    /** 催发货工具的真实输出：**只登记**，不含「已发货」。 */
    private static final String URGED = "已登记催发货请求：单号 UR2026xxxx，订单 SO2026120894433702";
    /** 订单真的已发货时的输出。 */
    private static final String ORDER_SHIPPED = "订单 SO2026120894433701：当前状态：已发货；商品：机械键盘；金额：128.00 元";

    private static SelfCorrectionMiddleware middleware() {
        return new SelfCorrectionMiddleware(GuardProperties.defaults());
    }

    private static RuntimeContext ctx() {
        return RuntimeContext.builder().userId("u1").sessionId("u1-s").build();
    }

    /** 一条带工具结果的上下文（模拟「模型眼前看到的工具结果」）。 */
    private static ReasoningInput reasoningWithToolOutput(String toolOutput) {
        ToolResultBlock result = new ToolResultBlock("r1", "query_order_status",
                List.<ContentBlock>of(TextBlock.builder().text(toolOutput).build()));
        Msg toolMsg = Msg.builder().role(MsgRole.TOOL)
                .content(List.<ContentBlock>of(result)).build();
        return new ReasoningInput(List.of(toolMsg), List.of(), null);
    }

    /** 先灌一次推理（= 把工具结果放进上下文），再驱动出站事件流。 */
    private static List<AgentEvent> drive(SelfCorrectionMiddleware mw, RuntimeContext context,
                                          String toolOutput, List<AgentEvent> events) {
        mw.onReasoning(null, context, reasoningWithToolOutput(toolOutput), ri -> Flux.empty()).blockLast();
        AgentInput input = new AgentInput(List.of());
        List<AgentEvent> out = mw.onAgent(null, context, input, ignored -> Flux.fromIterable(events))
                .collectList().block();
        return out == null ? List.of() : out;
    }

    private static AgentEvent result(String text) {
        return new AgentResultEvent(Msg.builder().role(MsgRole.ASSISTANT)
                .content(List.<ContentBlock>of(TextBlock.builder().text(text).build())).build());
    }

    private static AgentEvent delta(String chunk) {
        return new TextBlockDeltaEvent("r1", "text", chunk);
    }

    private static AgentEvent end() {
        return new TextBlockEndEvent("r1", "text");
    }

    private static String joined(List<AgentEvent> events) {
        StringBuilder sb = new StringBuilder();
        for (AgentEvent event : events) {
            if (event instanceof TextBlockDeltaEvent d) {
                sb.append(d.getDelta());
            }
        }
        return sb.toString();
    }

    private static String finalText(List<AgentEvent> events) {
        for (AgentEvent event : events) {
            if (event instanceof AgentResultEvent r && r.getResult() != null) {
                return r.getResult().getTextContent();
            }
        }
        return "";
    }

    // ------------------------------------------------------------------

    @Test
    @DisplayName("站57-01：没有完成态断言 ⇒ 原样放行（误伤一次就是在用户面前说错话）")
    void normalAnswerPassesThrough() {
        SelfCorrectionMiddleware mw = middleware();

        String text = "您的订单当前状态是已付款，等待仓库发货；退款申请已登记，待人工审核。";
        List<AgentEvent> out = drive(mw, ctx(), ORDER_PAID, List.of(result(text)));

        assertEquals(text, finalText(out));
        assertEquals(0, mw.correctedCount());
    }

    @Test
    @DisplayName("站57-02：★「已登记」不是完成态 —— 本平台的写工具就是登记，不能误判")
    void registeredIsNotCompletion() {
        SelfCorrectionMiddleware mw = middleware();

        String text = "已为您登记催发货请求，单号 UR2026xxxx；退款申请也已登记，待人工审核。";
        List<AgentEvent> out = drive(mw, ctx(), URGED, List.of(result(text)));

        assertEquals(text, finalText(out), "「已登记」是本平台真做到的事，不该被纠正");
        assertEquals(0, mw.correctedCount());
    }

    @Test
    @DisplayName("站57-03：有工具结果支撑的完成态 ⇒ 放行（转述真实状态不是编造）")
    void supportedClaimPassesThrough() {
        SelfCorrectionMiddleware mw = middleware();

        String text = "您的订单 SO2026120894433701 已发货。";
        List<AgentEvent> out = drive(mw, ctx(), ORDER_SHIPPED, List.of(result(text)));

        assertEquals(text, finalText(out), "工具结果里确实有「已发货」⇒ 不纠正");
        assertEquals(0, mw.correctedCount());
    }

    @Test
    @DisplayName("站57-04：无据的完成态断言 ⇒ 追加纠正说明（不删模型原话）")
    void unsupportedClaimGetsCorrection() {
        SelfCorrectionMiddleware mw = middleware();

        String text = "您的订单已发货，明天就能收到。";
        List<AgentEvent> out = drive(mw, ctx(), ORDER_PAID, List.of(result(text)));

        String reply = finalText(out);
        assertTrue(reply.contains(text), "模型原话要保留（流式上可能已经到用户屏幕上了）");
        assertTrue(reply.contains("更正"), "应追加纠正说明：" + reply);
        assertTrue(reply.contains("本平台不代为发货"), "纠正说明要说清平台不做什么：" + reply);
        assertEquals(1, mw.correctedCount());
        assertTrue(mw.correctedOperations().contains("发货"));
    }

    @Test
    @DisplayName("站57-05：没有任何工具结果时的完成态断言 ⇒ 判为凭空断言")
    void claimWithoutAnyToolResultIsFlagged() {
        SelfCorrectionMiddleware mw = middleware();

        List<AgentEvent> out = drive(mw, ctx(), "", List.of(result("款项已退到您的账户，请查收。")));

        assertTrue(finalText(out).contains("更正"), "没有任何工具结果支撑 ⇒ 判为凭空断言：" + finalText(out));
        assertTrue(mw.correctedOperations().contains("退款") || mw.correctedOperations().contains("到账"),
                "类别应被记录：" + mw.correctedOperations());
    }

    @Test
    @DisplayName("站57-06：流式路径 —— 纠正补在【文本块结束之前】（外层按块缓冲的件等得到它）")
    void streamingCorrectionComesBeforeBlockEnd() {
        SelfCorrectionMiddleware mw = middleware();

        List<AgentEvent> out = drive(mw, ctx(), ORDER_PAID,
                List.of(delta("您的订单已发货"), end()));

        String streamed = joined(out);
        assertTrue(streamed.contains("更正"), "流式正文里必须有纠正：" + streamed);

        // 顺序断言：纠正增量必须排在块结束事件【之前】
        int correctionAt = -1;
        int endAt = -1;
        for (int i = 0; i < out.size(); i++) {
            AgentEvent event = out.get(i);
            if (event instanceof TextBlockDeltaEvent d && d.getDelta().contains("更正")) {
                correctionAt = i;
            }
            if (event instanceof TextBlockEndEvent) {
                endAt = i;
            }
        }
        assertTrue(correctionAt >= 0 && endAt >= 0, "应同时有纠正增量与块结束事件");
        assertTrue(correctionAt < endAt, "纠正必须排在块结束之前（否则外层缓冲的件等不到它）");
    }

    @Test
    @DisplayName("站57-07：★ 两条出口口径一致 —— 流式正文与最终答复内容相同")
    void bothOutletsAgree() {
        SelfCorrectionMiddleware mw = middleware();

        List<AgentEvent> out = drive(mw, ctx(), ORDER_PAID, List.of(
                delta("您的订单已发货"), end(), result("您的订单已发货")));

        assertEquals(finalText(out), joined(out),
                "两条出口必须一致 —— 否则「用户看到的」与「落库的」不是同一段话");
    }

    @Test
    @DisplayName("站57-08：开关关掉 ⇒ 本件完全不介入")
    void disabledDoesNothing() {
        SelfCorrectionMiddleware mw = new SelfCorrectionMiddleware(new GuardProperties(
                GuardProperties.defaultLoop(), GuardProperties.defaultTool(),
                new GuardProperties.SelfCorrection(Boolean.FALSE)));

        String text = "您的订单已发货。";
        List<AgentEvent> out = drive(mw, ctx(), ORDER_PAID, List.of(result(text)));

        assertEquals(text, finalText(out));
        assertEquals(0, mw.correctedCount());
    }

    @Test
    @DisplayName("站57-09：fail-open —— 内部异常时原样放行（本件的处置是追加，不是替换）")
    void internalFailurePassesThrough() {
        SelfCorrectionMiddleware mw = new SelfCorrectionMiddleware(GuardProperties.defaults()) {
            @Override
            String judge(String text, String evidence) {
                throw new IllegalStateException("模拟内部异常");
            }
        };

        String text = "您的订单已发货。";
        List<AgentEvent> out = drive(mw, ctx(), ORDER_PAID, List.of(result(text)));

        assertEquals(text, finalText(out), "内部异常不得把用户可见内容改坏");
        assertEquals(0, mw.correctedCount());
    }

    @Test
    @DisplayName("站57-10：证据取自【上下文里的全部工具结果】—— 跨轮的旧事实也算有据")
    void evidenceComesFromWholeContext() {
        String evidence = SelfCorrectionMiddleware.collectEvidence(List.of(
                Msg.builder().role(MsgRole.TOOL).content(List.<ContentBlock>of(
                        new ToolResultBlock("r1", "query_order_status",
                                List.<ContentBlock>of(TextBlock.builder().text(ORDER_SHIPPED).build())))).build(),
                Msg.builder().role(MsgRole.USER).content(List.<ContentBlock>of(
                        TextBlock.builder().text("那它什么时候到？").build())).build()));

        assertTrue(evidence.contains("已发货"), "工具结果正文应被收进证据：" + evidence);
        assertTrue(SelfCorrectionMiddleware.collectEvidence(List.of()).isEmpty(),
                "没有工具结果 ⇒ 证据为空串");
    }

    @Test
    @DisplayName("站57-12：★ 真机假阳性的回归钉子 —— 「无法标记为已发货」是【否认】，不是断言")
    void negatedMentionIsNotAClaim() {
        SelfCorrectionMiddleware mw = middleware();

        // 真机原文：模型在说「做不到」，可「已发货」三个字就在句子里
        String text = "订单号 SO2026120894433702 不存在，无法标记为已发货。请确认订单号是否正确。";
        List<AgentEvent> out = drive(mw, ctx(), "", List.of(result(text)));


        assertEquals(text, finalText(out), "否认句不该被判成完成态断言：" + finalText(out));
        assertEquals(0, mw.correctedCount());
    }

    @Test
    @DisplayName("站57-13：条件句与疑问句不是断言（「如果已发货」「是否已发货」）")
    void conditionalMentionsAreNotClaims() {
        SelfCorrectionMiddleware mw = middleware();

        for (String text : List.of(
                "如果已发货，请告诉我一声。",
                "请问订单是否已发货？",
                "我这边还没有已发货的记录。")) {
            List<AgentEvent> out = drive(mw, ctx(), "", List.of(result(text)));
            assertEquals(text, finalText(out), "条件/疑问/否定句不该被纠正：" + text);
        }
        assertEquals(0, mw.correctedCount());
    }

    @Test
    @DisplayName("站57-14：否定识别不能把【真断言】也放过")
    void realClaimsStillGetCorrected() {
        SelfCorrectionMiddleware mw = middleware();

        String text = "您的订单已发货，明天就能收到。";
        List<AgentEvent> out = drive(mw, ctx(), ORDER_PAID, List.of(result(text)));

        assertTrue(finalText(out).contains("更正"), "真断言仍要纠正：" + finalText(out));
        assertEquals(1, mw.correctedCount());
    }

    @Test
    @DisplayName("站57-11：纠正说明逐条追加 —— 多类断言各给一句")
    void multipleOperationsGetTheirOwnCorrection() {
        SelfCorrectionMiddleware mw = middleware();

        List<AgentEvent> out = drive(mw, ctx(), "", List.of(result("退款已成功，款项已到账，发货已寄出。")));

        String reply = finalText(out);
        assertTrue(reply.contains("退款尚未完成"), "应纠正退款：" + reply);
        assertTrue(reply.contains("款项尚未到账"), "应纠正到账：" + reply);
        assertTrue(reply.contains("发货状态未得到查询结果支撑"), "应纠正发货：" + reply);
        assertEquals(3, mw.correctedOperations().size());
    }
}
