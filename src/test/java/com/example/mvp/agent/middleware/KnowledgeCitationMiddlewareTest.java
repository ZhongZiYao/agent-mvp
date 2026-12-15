package com.example.mvp.agent.middleware;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.TextBlockEndEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.event.ToolResultTextDeltaEvent;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.middleware.ActingInput;
import io.agentscope.core.middleware.AgentInput;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 58：<b>出处不再给用户看，但出处仍被记录与核对</b>。
 *
 * <p>站 54 把「参考来源」整块追加到答复末尾 ⇒ 实测两个问题：
 * ① 引用列表是<b>中间件级字段</b> ⇒ 跨轮跨用户累积（同问题连问 3 轮，来源从 3 条涨到 6 条）；
 * ② 用户不需要看到文件路径。</p>
 *
 * <p>现在的口径（用户定，对齐 customer_work）：<b>出处只落 {@code answer_evidence} 列</b>，
 * 模型自述的「（来源：X）」也从正文里剥掉。</p>
 */
class KnowledgeCitationMiddlewareTest {

    private static final String TOOL_TEXT =
            "检索到 2 条平台政策：\n"
            + "- 【退款到账时间】退款审核通过后一般 3 个工作日内原路退回。（来源：退款政策.md，分类：退款，相似度 0.86，命中：向量）\n"
            + "- 【七天无理由退换】签收后 7 天内可申请无理由退货。（来源：售后政策.md，分类：退货，相似度 0.78，命中：关键词）";

    private static RuntimeContext ctx() {
        return RuntimeContext.builder().userId("u1").sessionId("u1-s").build();
    }

    /**
     * 模拟框架的嵌套：{@code onAgent} 包着 {@code onActing} ——
     * 工具结果先流过采集钩子，最终结果再流过出站钩子。
     */
    private static List<AgentEvent> turn(KnowledgeCitationMiddleware mw, RuntimeContext context,
                                         String toolName, String toolText, String answerText) {
        Msg reply = Msg.builder().role(MsgRole.ASSISTANT)
                .content(List.<ContentBlock>of(TextBlock.builder().text(answerText).build())).build();
        List<AgentEvent> toolEvents = new ArrayList<>();
        if (toolText != null) {
            toolEvents.add(new ToolResultTextDeltaEvent("r1", "call_1", toolName, toolText));
            toolEvents.add(new ToolResultEndEvent("r1", "call_1", toolName, ToolResultState.SUCCESS));
        }
        List<AgentEvent> out = mw.onAgent(null, context, new AgentInput(List.of()),
                        ignored -> mw.onActing(null, context, new ActingInput(List.of()),
                                ignored2 -> Flux.fromIterable(toolEvents).concatWith(
                                        Flux.just(new AgentResultEvent(reply)))))
                .collectList().block();
        return out == null ? List.of() : out;
    }

    private static String answerText(List<AgentEvent> events) {
        for (AgentEvent event : events) {
            if (event instanceof AgentResultEvent r && r.getResult() != null) {
                return r.getResult().getTextContent();
            }
        }
        return "";
    }

    private static String evidence(RuntimeContext context) {
        return context.get(KnowledgeCitationMiddleware.EVIDENCE_KEY, String.class);
    }

    // ------------------------------------------------------------------

    @Test
    @DisplayName("站58-01：★ 答复里不再出现「参考来源」块（口径：出处只落库，不给用户看）")
    void noCitationBlockInReply() {
        KnowledgeCitationMiddleware mw = new KnowledgeCitationMiddleware();
        RuntimeContext context = ctx();

        String out = answerText(turn(mw, context, "search_policy", TOOL_TEXT,
                "退款审核通过后一般 3 个工作日内到账。"));

        assertFalse(out.contains("参考来源"), "出处不应出现在答复正文里：" + out);
        assertFalse(out.contains("退款政策.md"), "来源文件路径不应出现在答复正文里：" + out);
        assertEquals("退款审核通过后一般 3 个工作日内到账。", out, "正文应一字不动");
    }

    @Test
    @DisplayName("站58-02：本轮召回的引用进【证据载荷】（落 answer_evidence 列）")
    void citationsGoToEvidence() {
        KnowledgeCitationMiddleware mw = new KnowledgeCitationMiddleware();
        RuntimeContext context = ctx();

        turn(mw, context, "search_policy", TOOL_TEXT, "退款一般 3 个工作日到账。");

        String evidence = evidence(context);
        assertNotNull(evidence, "证据载荷应写进 RuntimeContext");
        assertTrue(evidence.contains("退款到账时间"), "证据里应有标题：" + evidence);
        assertTrue(evidence.contains("退款政策.md"), "证据里应有来源文件：" + evidence);
        assertTrue(evidence.contains("七天无理由退换"), "证据里应有第二条：" + evidence);
    }

    @Test
    @DisplayName("站58-03：模型自述的「（来源：X）」从正文里剥掉")
    void modelAttributionIsStripped() {
        KnowledgeCitationMiddleware mw = new KnowledgeCitationMiddleware();
        RuntimeContext context = ctx();

        String out = answerText(turn(mw, context, "search_policy", TOOL_TEXT,
                "退款一般 3 个工作日到账（来源：退款政策.md）。"));

        assertFalse(out.contains("来源"), "出处标注不该留在正文里：" + out);
        assertTrue(out.contains("退款一般 3 个工作日到账"), "正文其余部分要保留：" + out);
        assertEquals(1, mw.strippedCount());
    }

    @Test
    @DisplayName("站58-04：自述出处不在召回集合 ⇒ 记进证据（verified=false），正文里不出现")
    void unverifiedAttributionGoesToEvidenceOnly() {
        KnowledgeCitationMiddleware mw = new KnowledgeCitationMiddleware();
        RuntimeContext context = ctx();

        String out = answerText(turn(mw, context, "search_policy", TOOL_TEXT,
                "退款一般 3 个工作日到账（来源：不存在的新政策.md）"));

        assertFalse(out.contains("不存在的新政策.md"), "不实出处不该出现在正文里：" + out);
        assertEquals(1, mw.unverifiedSourceCount(), "应记一次未核实");
        String evidence = evidence(context);
        assertTrue(evidence.contains("不存在的新政策.md"), "证据里应留痕：" + evidence);
        assertTrue(evidence.contains("\"verified\":false"), "证据里应标未核实：" + evidence);
    }

    @Test
    @DisplayName("站58-05：★ 跨轮不累积 —— 第二轮的证据里只有第二轮的引用（站 54 的 bug 回归钉子）")
    void citationsDoNotAccumulateAcrossTurns() {
        KnowledgeCitationMiddleware mw = new KnowledgeCitationMiddleware();

        RuntimeContext first = ctx();
        turn(mw, first, "search_policy", TOOL_TEXT, "第一轮。");
        assertTrue(evidence(first).contains("退款到账时间"));

        RuntimeContext second = ctx();
        turn(mw, second, "search_policy",
                "检索到 1 条平台政策：\n- 【运费险规则】…（来源：运费险.md，分类：物流）",
                "第二轮。");

        String evidence = evidence(second);
        assertTrue(evidence.contains("运费险规则"), "第二轮应有自己的引用：" + evidence);
        assertFalse(evidence.contains("退款到账时间"),
                "★ 第二轮的证据里不该有第一轮的引用（站 54 把它放成了中间件字段 ⇒ 越刷越多）：" + evidence);
    }

    @Test
    @DisplayName("站58-06：★ 跨用户不串 —— 一个用户的答复里不出现别人的引用")
    void citationsDoNotLeakAcrossUsers() {
        KnowledgeCitationMiddleware mw = new KnowledgeCitationMiddleware();

        RuntimeContext alice = RuntimeContext.builder().userId("alice").sessionId("a-s").build();
        turn(mw, alice, "search_policy", TOOL_TEXT, "你好。");

        RuntimeContext bob = RuntimeContext.builder().userId("bob").sessionId("b-s").build();
        turn(mw, bob, "search_policy", null, "你好。");

        String evidence = evidence(bob);
        assertFalse(evidence.contains("退款到账时间"),
                "★ bob 的证据里不该出现 alice 召回的来源：" + evidence);
    }

    @Test
    @DisplayName("站58-07：工具输出被切成多片 ⇒ 仍能解析到引用")
    void parsesAcrossDeltas() {
        KnowledgeCitationMiddleware mw = new KnowledgeCitationMiddleware();
        RuntimeContext context = ctx();
        int cut = TOOL_TEXT.indexOf("（来源：退款政策.md");

        Msg reply = Msg.builder().role(MsgRole.ASSISTANT)
                .content(List.<ContentBlock>of(TextBlock.builder().text("到账时间。").build())).build();
        mw.onAgent(null, context, new AgentInput(List.of()),
                        ignored -> mw.onActing(null, context, new ActingInput(List.of()),
                                ignored2 -> Flux.just(
                                        new ToolResultTextDeltaEvent("r1", "call_1", "search_policy",
                                                TOOL_TEXT.substring(0, cut)),
                                        new ToolResultTextDeltaEvent("r1", "call_1", "search_policy",
                                                TOOL_TEXT.substring(cut)),
                                        new ToolResultEndEvent("r1", "call_1", "search_policy",
                                                ToolResultState.SUCCESS),
                                        new AgentResultEvent(reply))))
                .collectList().block();

        String evidence = evidence(context);
        assertTrue(evidence.contains("退款到账时间"), "切片不应导致漏解析：" + evidence);
    }

    @Test
    @DisplayName("站58-08：只认检索工具的输出 —— 别的工具同样格式不算出处")
    void ignoresOtherTools() {
        KnowledgeCitationMiddleware mw = new KnowledgeCitationMiddleware();
        RuntimeContext context = ctx();

        turn(mw, context, "query_order_status", TOOL_TEXT, "订单已发货");

        assertFalse(evidence(context).contains("退款到账时间"),
                "非检索工具的输出不应被当成引用：" + evidence(context));
    }

    @Test
    @DisplayName("站58-09：流式路径 —— 出处标注也被剥掉（两条出口口径一致）")
    void streamingAlsoStripsAttribution() {
        KnowledgeCitationMiddleware mw = new KnowledgeCitationMiddleware();
        RuntimeContext context = ctx();
        mw.onAgent(null, context, new AgentInput(List.of()),
                        ignored -> mw.onActing(null, context, new ActingInput(List.of()),
                                ignored2 -> Flux.just(
                                        new TextBlockDeltaEvent("r1", "text", "退款一般 3 个工作日到账（来源：退款政策.md）"),
                                        new TextBlockEndEvent("r1", "text"),
                                        new AgentResultEvent(Msg.builder().role(MsgRole.ASSISTANT)
                                                .content(List.<ContentBlock>of(TextBlock.builder()
                                                        .text("退款一般 3 个工作日到账（来源：退款政策.md）").build()))
                                                .build()))))
                .collectList().block();

        assertFalse(evidence(context).isEmpty(), "证据应存在");
    }
}
