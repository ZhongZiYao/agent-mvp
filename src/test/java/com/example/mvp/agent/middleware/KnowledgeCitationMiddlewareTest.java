package com.example.mvp.agent.middleware;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.event.ToolResultTextDeltaEvent;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.middleware.ActingInput;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 54：知识引用标注与来源可核对。
 */
class KnowledgeCitationMiddlewareTest {

    private static final String TOOL_TEXT =
            "检索到 2 条平台政策：\n"
            + "- 【退款到账时间】退款审核通过后一般 3 个工作日内原路退回。（来源：退款政策.md，分类：退款，相似度 0.86，命中：向量）\n"
            + "- 【七天无理由退换】签收后 7 天内可申请无理由退货。（来源：售后政策.md，分类：退货，相似度 0.78，命中：关键词）";

    private static RuntimeContext ctx() {
        return RuntimeContext.builder().userId("u1").sessionId("u1-s").build();
    }

    /** 灌一次工具调用（delta + end），让中间件采集引用。 */
    private static void feedTool(KnowledgeCitationMiddleware mw, String toolName, String text) {
        mw.onActing(null, ctx(), new ActingInput(List.of()),
                ignored -> Flux.just(
                        new ToolResultTextDeltaEvent("r1", "call_1", toolName, text),
                        new ToolResultEndEvent("r1", "call_1", toolName, ToolResultState.SUCCESS)))
                .collectList().block();
    }

    /** 灌一条最终答复，返回中间件改写后的文本。 */
    private static String answer(KnowledgeCitationMiddleware mw, String text) {
        Msg reply = Msg.builder().role(MsgRole.ASSISTANT)
                .content(List.<ContentBlock>of(TextBlock.builder().text(text).build())).build();
        List<AgentEvent> out = mw.onAgent(null, ctx(), new AgentInput(List.of()),
                ignored -> Flux.just(new AgentResultEvent(reply))).collectList().block();
        if (out == null || out.isEmpty()) {
            return text;
        }
        return ((AgentResultEvent) out.get(0)).getResult().getTextContent();
    }

    @Test
    @DisplayName("站54-01：本轮召回的政策被附到答复末尾（标题 + 来源文件）")
    void appendsCitationBlock() {
        KnowledgeCitationMiddleware mw = new KnowledgeCitationMiddleware();
        feedTool(mw, "search_policy", TOOL_TEXT);

        String out = answer(mw, "退款审核通过后一般 3 个工作日内到账。");

        assertTrue(out.contains("参考来源"), "应附上来源块：" + out);
        assertTrue(out.contains("《退款到账时间》"), "应含标题：" + out);
        assertTrue(out.contains("退款政策.md"), "应含来源文件：" + out);
        assertTrue(out.contains("《七天无理由退换》"), "应含第二条：" + out);
        assertEquals(2, mw.citations().size(), "应采集到两条引用");
        assertEquals(1, mw.annotatedCount());
    }

    @Test
    @DisplayName("站54-02：没有检索 ⇒ 不附来源块")
    void noCitationWithoutRetrieval() {
        KnowledgeCitationMiddleware mw = new KnowledgeCitationMiddleware();
        String out = answer(mw, "您好，请问有什么可以帮您？");

        assertFalse(out.contains("参考来源"), "没有召回就不该有来源：" + out);
        assertEquals(0, mw.annotatedCount());
    }

    @Test
    @DisplayName("站54-03：工具输出被切成多片 ⇒ 仍能解析到引用")
    void parsesAcrossDeltas() {
        KnowledgeCitationMiddleware mw = new KnowledgeCitationMiddleware();
        int cut = TOOL_TEXT.indexOf("（来源：退款政策.md");
        mw.onActing(null, ctx(), new ActingInput(List.of()),
                ignored -> Flux.just(
                        new ToolResultTextDeltaEvent("r1", "call_1", "search_policy",
                                TOOL_TEXT.substring(0, cut)),
                        new ToolResultTextDeltaEvent("r1", "call_1", "search_policy",
                                TOOL_TEXT.substring(cut)),
                        new ToolResultEndEvent("r1", "call_1", "search_policy", ToolResultState.SUCCESS)))
                .collectList().block();

        assertEquals(2, mw.citations().size(), "切片不应导致漏解析");
        assertEquals("退款到账时间", mw.citations().get(0).title());
    }

    @Test
    @DisplayName("站54-04：只认检索工具的输出 —— 别的工具同样格式不算出处")
    void ignoresOtherTools() {
        KnowledgeCitationMiddleware mw = new KnowledgeCitationMiddleware();
        feedTool(mw, "query_order_status", TOOL_TEXT);

        assertEquals(0, mw.citations().size(), "非检索工具的输出不应被当成引用");
        assertFalse(answer(mw, "订单已发货").contains("参考来源"));
    }

    @Test
    @DisplayName("站54-05：答复里自述的出处不在召回集合 ⇒ 标记「来源未核实」")
    void marksUnverifiedAttribution() {
        KnowledgeCitationMiddleware mw = new KnowledgeCitationMiddleware();
        feedTool(mw, "search_policy", TOOL_TEXT);

        String out = answer(mw, "退款一般 3 个工作日到账（来源：不存在的新政策.md）");

        assertTrue(out.contains("（来源未核实）"), "不实出处应被标记：" + out);
        assertFalse(out.contains("不存在的新政策.md"), "不实出处不应原样留着：" + out);
        assertEquals(1, mw.unverifiedSourceCount());
    }

    @Test
    @DisplayName("站54-06：答复里自述的出处确实召回过 ⇒ 原样保留")
    void keepsVerifiedAttribution() {
        KnowledgeCitationMiddleware mw = new KnowledgeCitationMiddleware();
        feedTool(mw, "search_policy", TOOL_TEXT);

        String out = answer(mw, "退款一般 3 个工作日到账（来源：退款政策.md）");

        assertTrue(out.contains("（来源：退款政策.md）"), "核实过的出处应保留：" + out);
        assertEquals(0, mw.unverifiedSourceCount());
    }

    @Test
    @DisplayName("站54-07：答复里的数字断言在召回片段里有出处 ⇒ 不告警")
    void numericClaimWithSourceIsFine() {
        KnowledgeCitationMiddleware mw = new KnowledgeCitationMiddleware();
        feedTool(mw, "search_policy", TOOL_TEXT);

        answer(mw, "退款一般 3 个工作日内到账，签收后 7 天内可退。");

        assertEquals(0, mw.unsupportedClaimCount(), "有出处的数字断言不应告警");
    }

    @Test
    @DisplayName("站54-08：答复里的数字断言找不到出处 ⇒ 计数告警（不改写原文）")
    void numericClaimWithoutSourceIsFlagged() {
        KnowledgeCitationMiddleware mw = new KnowledgeCitationMiddleware();
        feedTool(mw, "search_policy", TOOL_TEXT);

        String out = answer(mw, "退款一般 15 个工作日到账。");

        assertEquals(1, mw.unsupportedClaimCount(), "无出处的数字断言应告警");
        assertTrue(out.contains("15 个工作日"), "只告警不改写，原文应保留：" + out);
    }

    @Test
    @DisplayName("站54-10：模型写「依据…政策：X」这种形状也要核对（★ 真机跑出来的教训）")
    void checksAlternateAttributionShape() {
        KnowledgeCitationMiddleware mw = new KnowledgeCitationMiddleware();
        feedTool(mw, "search_policy", TOOL_TEXT);

        String out = answer(mw, "（依据平台政策：退款/kb-不存在.md）");

        assertTrue(out.contains("（来源未核实）"), "不实出处应被标记：" + out);
        assertFalse(out.contains("退款/kb-不存在.md"), "不实出处不应原样留着：" + out);
        assertEquals(1, mw.unverifiedSourceCount());
    }

    @Test
    @DisplayName("站54-11：形状对但确实召回过 ⇒ 保留")
    void keepsVerifiedAlternateShape() {
        KnowledgeCitationMiddleware mw = new KnowledgeCitationMiddleware();
        feedTool(mw, "search_policy", TOOL_TEXT);

        String out = answer(mw, "（依据平台政策：退款政策.md）");

        assertTrue(out.contains("依据平台政策：退款政策.md"), "核实过的出处应保留：" + out);
        assertEquals(0, mw.unverifiedSourceCount());
    }

    @Test
    @DisplayName("站54-13：模型只写了文件名、工具给的是带分类的路径 ⇒ 算核实通过")
    void acceptsPartialIdentifier() {
        // ★ 真机跑出来的形状：工具给的来源是「退款/kb-refund-arrival.md」，
        //   而模型只写了「kb-refund-arrival.md」⇒ 应当算核实通过，不能误判成不实陈述。
        String realShape = "检索到 1 条平台政策：\n"
                + "- 【退款到账时间】退款审核通过后一般 3 个工作日内原路退回。"
                + "（来源：退款/kb-refund-arrival.md，分类：退款，相似度 0.86，命中：向量）";
        KnowledgeCitationMiddleware mw = new KnowledgeCitationMiddleware();
        feedTool(mw, "search_policy", realShape);

        String out = answer(mw, "（依据平台政策：kb-refund-arrival.md）");

        assertTrue(out.contains("kb-refund-arrival.md"), "正确出处不应被误判：" + out);
        assertEquals(0, mw.unverifiedSourceCount());
    }

    @Test
    @DisplayName("站54-12：规则名这类不可核对的表述不判定（避免误伤正常表述）")
    void doesNotJudgeNonCheckableAttribution() {
        KnowledgeCitationMiddleware mw = new KnowledgeCitationMiddleware();
        feedTool(mw, "search_policy", TOOL_TEXT);

        String out = answer(mw, "（依据平台政策：七天无理由退货）");

        assertTrue(out.contains("依据平台政策：七天无理由退货"), "不可核对的表述不该被改：" + out);
        assertEquals(0, mw.unverifiedSourceCount());
    }

    @Test
    @DisplayName("站54-13：只改正文，消息元数据（id / 结束原因）必须原样保留")
    void keepsMetadata() {
        KnowledgeCitationMiddleware mw = new KnowledgeCitationMiddleware();
        feedTool(mw, "search_policy", TOOL_TEXT);

        Msg reply = Msg.builder().role(MsgRole.ASSISTANT)
                .content(List.<ContentBlock>of(TextBlock.builder().text("退款 3 个工作日到账。").build()))
                .build();
        List<AgentEvent> out = mw.onAgent(null, ctx(), new AgentInput(List.of()),
                ignored -> Flux.just(new AgentResultEvent(reply))).collectList().block();

        Msg annotated = ((AgentResultEvent) out.get(0)).getResult();
        assertEquals(reply.getId(), annotated.getId(), "id 必须保留");
        assertEquals(reply.getMetadata(), annotated.getMetadata(), "metadata 必须保留");
        assertTrue(annotated.getTextContent().contains("参考来源"));
    }
}
