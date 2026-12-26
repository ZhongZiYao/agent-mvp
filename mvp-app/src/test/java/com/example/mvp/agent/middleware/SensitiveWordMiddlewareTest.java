package com.example.mvp.agent.middleware;

import com.example.mvp.agent.sensitive.SensitiveWordMatcher;
import com.example.mvp.agent.config.SensitiveWordProperties;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.TextBlockEndEvent;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.middleware.AgentInput;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 55：出站内容风控（敏感词拦截）中间件的单件测试。
 *
 * <p><b>每个用例钉一个失效模式</b>：不误伤 / 打码等长 / 整条替换 / 最强档位 /
 * 跨片漏词 / 拦一半还在吐 / 流末吞字 / fail-closed 放行原文 / 开关关掉后不介入。</p>
 *
 * <p><b>为什么必须单独测流式路径</b>：站 4 的老坑就是「治理能力只接在被测试的那条路上」——
 * 只改最终答复、流式分片原样出网。本类的流式用例与最终答复用例<b>各占一半</b>，
 * 不是「顺便加一条」。</p>
 */
class SensitiveWordMiddlewareTest {

    private static final String BLOCK_WORD = "代开发票";
    private static final String MASK_WORD = "加微信";
    private static final String FALLBACK = SensitiveWordProperties.DEFAULT_BLOCKED_REPLY;

    // ------------------------------------------------------------------
    // 夹具
    // ------------------------------------------------------------------

    private static SensitiveWordMiddleware middleware() {
        return new SensitiveWordMiddleware(new SensitiveWordProperties(
                Boolean.TRUE, List.of(BLOCK_WORD), List.of(MASK_WORD), null));
    }

    private static SensitiveWordMiddleware middleware(List<String> block, List<String> mask) {
        return new SensitiveWordMiddleware(new SensitiveWordProperties(
                Boolean.TRUE, block, mask, null));
    }

    /** 直接驱动中间件：把给定事件流灌进去，看它吐出什么。 */
    private static List<AgentEvent> drive(SensitiveWordMiddleware mw, List<AgentEvent> events) {
        AgentInput input = new AgentInput(List.of());
        List<AgentEvent> out = mw.onAgent(null,
                        RuntimeContext.builder().userId("u1").sessionId("u1-s").build(),
                        input, ignored -> Flux.fromIterable(events))
                .collectList()
                .block();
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
    // 最终答复
    // ------------------------------------------------------------------

    @Test
    @DisplayName("站55-10：正常客服答复原样放行 —— 误伤一次就是一次功能故障")
    void normalReplyPassesThroughUntouched() {
        SensitiveWordMiddleware mw = middleware();
        String text = "您好，您的订单 SO202612150001 已发货，金额 299.00 元。";

        List<AgentEvent> out = drive(mw, List.of(result(text)));

        assertEquals(text, finalText(out), "正常答复一字不动");
        assertEquals(0, mw.blockedCount());
        assertEquals(0, mw.maskedCount());
    }

    @Test
    @DisplayName("站55-11：MASK 档 ⇒ 逐字打码放行，答复其余部分一字不动")
    void maskTierKeepsTheRestOfText() {
        SensitiveWordMiddleware mw = middleware();

        String text = "好的，请" + MASK_WORD + "联系我。";
        List<AgentEvent> out = drive(mw, List.of(result(text)));

        String masked = finalText(out);
        assertEquals("好的，请***联系我。", masked);
        assertFalse(masked.contains(MASK_WORD), "命中词不得以明文残留");
        assertEquals(1, mw.maskedCount());
        assertEquals(0, mw.blockedCount(), "MASK 档不整条拦");
    }

    @Test
    @DisplayName("站55-12：BLOCK 档 ⇒ 整条替换为兜底话术，原文一个字都不剩")
    void blockTierReplacesWholeReply() {
        SensitiveWordMiddleware mw = middleware();
        String text = "可以帮您" + BLOCK_WORD + "，请提供抬头。";

        List<AgentEvent> out = drive(mw, List.of(result(text)));

        String reply = finalText(out);
        assertEquals(FALLBACK, reply, "应整条替换为兜底话术");
        assertFalse(reply.contains(BLOCK_WORD), "命中词不得以明文残留");
        assertEquals(1, mw.blockedCount());
    }

    @Test
    @DisplayName("站55-13：档位取最强 —— 一条 BLOCK 不会被一条 MASK 顶掉")
    void strongestTierWinsWithinOneReply() {
        SensitiveWordMiddleware mw = middleware();

        List<AgentEvent> out = drive(mw, List.of(result("请" + MASK_WORD + "，然后" + BLOCK_WORD)));

        assertEquals(FALLBACK, finalText(out));
        assertEquals(1, mw.blockedCount());
        assertEquals(0, mw.maskedCount(), "整条已被拦下，不该再记一次打码");
    }

    @Test
    @DisplayName("站55-14：命中词面被记录（真机观测与事后追责的抓手）")
    void hitWordsAreRecorded() {
        SensitiveWordMiddleware mw = middleware();

        drive(mw, List.of(result("请" + MASK_WORD + "联系我")));

        assertTrue(mw.hits().contains(MASK_WORD), "命中词应被记录：" + mw.hits());
    }

    // ------------------------------------------------------------------
    // 流式正文
    // ------------------------------------------------------------------

    @Test
    @DisplayName("站55-15：流式 —— 词被切在两个分片之间也不得出网明文")
    void splitWordDoesNotLeakInStream() {
        SensitiveWordMiddleware mw = middleware();

        List<AgentEvent> out = drive(mw, List.of(delta("请加微"), delta("信联系我"), end()));
        String streamed = joined(out);

        assertFalse(streamed.contains(MASK_WORD), "跨片的词漏出去了，实际: " + streamed);
        assertTrue(streamed.contains("***"), "应打码后放行，实际: " + streamed);
        assertEquals("请***联系我", streamed, "正文其余部分必须一字不动");
    }

    @Test
    @DisplayName("站55-16：流式 —— BLOCK 命中后，后续原文一律不再吐出")
    void streamStopsAfterBlockHit() {
        SensitiveWordMiddleware mw = middleware();

        List<AgentEvent> out = drive(mw, List.of(
                delta("可以帮您"),
                delta(BLOCK_WORD),
                delta("，请提供抬头"),
                end()));
        String streamed = joined(out);

        assertFalse(streamed.contains(BLOCK_WORD), "命中词漏出去了，实际: " + streamed);
        assertFalse(streamed.contains("请提供抬头"), "命中之后的原文必须停住，实际: " + streamed);
        assertTrue(streamed.contains(FALLBACK), "应补一条兜底话术，实际: " + streamed);
        assertEquals(1, mw.blockedCount());
    }

    @Test
    @DisplayName("站55-17：流末兜底 —— 上游不发块结束时，缓冲区里的尾巴仍须过滤后放出")
    void streamFlushIsFailClosed() {
        // 「加微信」同时是「加微信代收」的前缀 ⇒ 整词会被留住等下一片；
        // 上游就此中断（没有块结束事件）⇒ 只能靠流末兜底把它放出去。
        SensitiveWordMiddleware mw = middleware(List.of(), List.of(MASK_WORD, MASK_WORD + "代收"));

        List<AgentEvent> out = drive(mw, List.of(delta("请" + MASK_WORD)));
        String streamed = joined(out);

        assertFalse(streamed.contains(MASK_WORD), "尾巴里的词必须打码后放出，实际: " + streamed);
        assertTrue(streamed.endsWith("***"), "尾巴应被补发出来，实际: " + streamed);
        assertEquals(("请" + MASK_WORD).length(), streamed.length(), "等长掩码 ⇒ 总长度不变");
    }

    @Test
    @DisplayName("站55-18：掩码等长 ⇒ 流式输出的长度与原文一致（切分点没错位）")
    void maskedStreamKeepsOriginalLength() {
        SensitiveWordMiddleware mw = middleware();
        String original = "您好，请" + MASK_WORD + "联系我";

        List<AgentEvent> out = drive(mw, List.of(delta(original), end()));

        assertEquals(original.length(), joined(out).length(),
                "掩码改变了长度 ⇒ 原文第 N 字与掩码后第 N 字不再对应，切分点就错了");
    }

    // ------------------------------------------------------------------
    // 失效模式
    // ------------------------------------------------------------------

    @Test
    @DisplayName("站55-19：fail-closed —— 过滤器自身故障时不得放行原文")
    void filterFailureDoesNotLeakOriginalText() {
        SensitiveWordMatcher broken = new SensitiveWordMatcher(List.of(), List.of()) {
            @Override
            public SensitiveWordMatcher.Result scan(String text) {
                throw new IllegalStateException("模拟过滤器故障");
            }
        };
        SensitiveWordMiddleware mw = new SensitiveWordMiddleware(
                new SensitiveWordProperties(Boolean.TRUE, List.of(), List.of(), null), broken);

        String text = "这段文字里有不该出网的内容";
        List<AgentEvent> out = drive(mw, List.of(result(text), delta(text), end()));

        assertFalse(finalText(out).contains(text), "故障时最终答复不得放行原文");
        assertEquals(FALLBACK, finalText(out), "应整条换成兜底话术");
        assertFalse(joined(out).contains(text), "故障时流式分片不得放行原文");
    }

    @Test
    @DisplayName("站55-20：开关关掉后本件完全不介入（连计数都不动）")
    void disabledMiddlewareDoesNothing() {
        SensitiveWordMiddleware mw = new SensitiveWordMiddleware(new SensitiveWordProperties(
                Boolean.FALSE, List.of(BLOCK_WORD), List.of(MASK_WORD), null));
        String text = "可以帮您" + BLOCK_WORD + "。";

        List<AgentEvent> out = drive(mw, List.of(result(text)));

        assertEquals(text, finalText(out), "关掉后原文原样放行");
        assertEquals(0, mw.blockedCount());
        assertEquals(0, mw.maskedCount());
    }

    @Test
    @DisplayName("站55-21：词表配成空列表 ⇒ 恒放行（与「忘了配」不是同一件事）")
    void emptyWordListNeverBlocks() {
        SensitiveWordMiddleware mw = middleware(List.of(), List.of());
        String text = "可以帮您" + BLOCK_WORD + "。";

        List<AgentEvent> out = drive(mw, List.of(result(text)));

        assertEquals(text, finalText(out));
        assertEquals(0, mw.blockedCount());
    }
}
