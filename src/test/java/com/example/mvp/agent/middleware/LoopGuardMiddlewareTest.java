package com.example.mvp.agent.middleware;

import com.example.mvp.config.GuardProperties;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.event.ExceedMaxItersEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.TextBlockEndEvent;
import io.agentscope.core.event.TextBlockStartEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.middleware.ActingInput;
import io.agentscope.core.middleware.AgentInput;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 13：<b>循环守卫</b>的单测。
 *
 * <p><b>本类钉住的三条语义</b>：</p>
 * <ol>
 *   <li><b>签名必须含入参</b> —— 同一个工具连查 5 个订单是正常业务，
 *       只按工具名计数会误报（customer_work 的注释里专门记了这条坑）；</li>
 *   <li><b>只在恰好触达阈值那次告警</b> —— 继续涨下去每轮报一次会把日志刷成噪音；</li>
 *   <li><b>轮次耗尽时的去向说明要补两处</b> —— 流式（增量）与同步（最终结果）
 *       各看各的事件，只补一处就有一类用户看不到。</li>
 * </ol>
 *
 * <p><b>不联网、不烧 token</b>：全部用合成事件流驱动中间件的钩子。</p>
 */
class LoopGuardMiddlewareTest {

    private static final String NOTICE = "【系统提示：本轮已达上限】";

    /** 造一个循环守卫。 */
    private static LoopGuardMiddleware guard(int threshold, String notice) {
        GuardProperties props = new GuardProperties(
                new GuardProperties.Loop(Boolean.TRUE, Integer.valueOf(threshold), notice),
                GuardProperties.defaultTool(), GuardProperties.defaultSelfCorrection());
        return new LoopGuardMiddleware(props);
    }

    /** 造一个工具调用块。 */
    private static ToolUseBlock call(String id, String name, Map<String, Object> input) {
        return new ToolUseBlock(id, name, input, null);
    }

    /**
     * 驱动一次 {@code onActing}，返回下游真正收到的 {@link ActingInput}。
     */
    private static ActingInput driveActing(LoopGuardMiddleware mw, RuntimeContext ctx,
                                            List<ToolUseBlock> calls) {
        AtomicReference<ActingInput> seen = new AtomicReference<>();
        mw.onActing(null, ctx, new ActingInput(calls), input -> {
            seen.set(input);
            return Flux.empty();
        }).collectList().block();
        return seen.get();
    }

    /**
     * 驱动一次 {@code onAgent}，返回改写后的事件流。
     */
    private static List<AgentEvent> driveAgent(LoopGuardMiddleware mw, List<AgentEvent> events) {
        RuntimeContext ctx = RuntimeContext.builder().userId("u1").sessionId("u1-s").build();
        return mw.onAgent(null, ctx, new AgentInput(List.of()), input -> Flux.fromIterable(events))
                .collectList()
                .block();
    }

    // ------------------------------------------------------------------
    // 计数与告警
    // ------------------------------------------------------------------

    @Test
    @DisplayName("站13-04：同一工具同一参数连续 3 次 —— 恰好告警一次，第 4 次不再告警")
    void repeatedCallWarnsExactlyAtThreshold() {
        LoopGuardMiddleware mw = guard(3, "");
        RuntimeContext ctx = RuntimeContext.builder().userId("u1").sessionId("u1-s").build();
        ToolUseBlock same = call("call_1", "query_order_status", Map.of("orderId", "SO1"));

        for (int i = 0; i < 4; i++) {
            driveActing(mw, ctx, List.of(same));
        }

        assertEquals(1, mw.repeatedWarnings(),
                "只在恰好触达阈值那次告警 —— 再往后每轮都报会把日志刷成噪音");
    }

    @Test
    @DisplayName("站13-05：同一工具不同参数 —— 不告警（不能把正常业务误报成循环）")
    void differentArgumentsAreNotCountedAsLoop() {
        LoopGuardMiddleware mw = guard(3, "");
        RuntimeContext ctx = RuntimeContext.builder().userId("u1").sessionId("u1-s").build();

        for (int i = 1; i <= 5; i++) {
            driveActing(mw, ctx, List.of(
                    call("call_" + i, "query_order_status", Map.of("orderId", "SO" + i))));
        }

        assertEquals(0, mw.repeatedWarnings(),
                "用户连查 5 个订单是正常业务 —— 只按工具名计数会误报");
    }

    @Test
    @DisplayName("站13-06：入参键顺序不同也算同一签名")
    void signatureIgnoresKeyOrder() {
        Map<String, Object> a = new LinkedHashMap<>();
        a.put("orderId", "SO1");
        a.put("page", 1);
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("page", 1);
        b.put("orderId", "SO1");

        assertEquals(LoopGuardMiddleware.signatureOf(call("c1", "t", a)),
                LoopGuardMiddleware.signatureOf(call("c2", "t", b)),
                "入参 map 的键顺序不同不该算成两次不同调用");
    }

    @Test
    @DisplayName("站13-07：守卫关闭时既不计数也不告警")
    void disabledGuardDoesNothing() {
        GuardProperties props = new GuardProperties(
                new GuardProperties.Loop(Boolean.FALSE, Integer.valueOf(3), NOTICE),
                GuardProperties.defaultTool(), GuardProperties.defaultSelfCorrection());
        LoopGuardMiddleware mw = new LoopGuardMiddleware(props);
        RuntimeContext ctx = RuntimeContext.builder().userId("u1").sessionId("u1-s").build();

        for (int i = 0; i < 5; i++) {
            driveActing(mw, ctx, List.of(call("call_" + i, "query_order_status", Map.of("orderId", "SO1"))));
        }

        assertEquals(0, mw.repeatedWarnings());
        assertEquals(0, mw.exhaustedCount());
    }

    // ------------------------------------------------------------------
    // 轮次耗尽 → 去向说明
    // ------------------------------------------------------------------

    @Test
    @DisplayName("站13-08：轮次耗尽 —— 流式路径在文本块结束【之前】补一段说明")
    void exhaustedNoticeIsStreamedBeforeBlockEnd() {
        LoopGuardMiddleware mw = guard(3, NOTICE);

        List<AgentEvent> out = driveAgent(mw, List.of(
                new ExceedMaxItersEvent("r1", 3, 3),
                new TextBlockStartEvent("r1", "text"),
                new TextBlockDeltaEvent("r1", "text", "抱歉"),
                new TextBlockEndEvent("r1", "text")));

        int noticeIdx = indexOfDelta(out, NOTICE);
        int endIdx = indexOfEnd(out);
        assertTrue(noticeIdx >= 0, "流式路径必须补出说明增量，实际事件: " + out);
        assertTrue(endIdx >= 0, "应当仍然保留原来的块结束事件");
        assertTrue(noticeIdx < endIdx,
                "说明必须补在块结束【之前】 —— 结束之后再追加，外层按块缓冲的脱敏件等不到放行");
    }

    @Test
    @DisplayName("站13-09：轮次耗尽 —— 同步路径在最终结果上追加说明")
    void exhaustedNoticeIsAppendedToFinalResult() {
        LoopGuardMiddleware mw = guard(3, NOTICE);
        Msg reply = Msg.builder().role(MsgRole.ASSISTANT)
                .content(TextBlock.builder().text("已为您查询。").build())
                .build();

        List<AgentEvent> out = driveAgent(mw, List.of(
                new ExceedMaxItersEvent("r1", 3, 3),
                new AgentResultEvent(reply)));

        AgentResultEvent result = out.stream()
                .filter(e -> e instanceof AgentResultEvent)
                .map(e -> (AgentResultEvent) e)
                .findFirst()
                .orElseThrow(() -> new AssertionError("应当有最终结果事件，实际: " + out));
        assertTrue(result.getResult().getTextContent().contains(NOTICE),
                "同步出口只看最终结果，说明必须在这里，实际: " + result.getResult().getTextContent());
        assertTrue(result.getResult().getTextContent().startsWith("已为您查询。"),
                "说明是【追加】，不能把原有答复替换掉");
    }

    @Test
    @DisplayName("站13-10：说明配成空白 —— 用户的答复一个字都不动")
    void emptyNoticeLeavesReplyUntouched() {
        LoopGuardMiddleware mw = guard(3, "");
        Msg reply = Msg.builder().role(MsgRole.ASSISTANT)
                .content(TextBlock.builder().text("已为您查询。").build())
                .build();

        List<AgentEvent> out = driveAgent(mw, List.of(
                new ExceedMaxItersEvent("r1", 3, 3),
                new AgentResultEvent(reply)));

        AgentResultEvent result = out.stream()
                .filter(e -> e instanceof AgentResultEvent)
                .map(e -> (AgentResultEvent) e)
                .findFirst()
                .orElseThrow(() -> new AssertionError("应当有最终结果事件"));
        assertEquals("已为您查询。", result.getResult().getTextContent(),
                "说明为空时不得污染用户看到的答复");
        assertEquals(1, mw.exhaustedCount(), "轮次耗尽仍然要记一次（只是不给用户看）");
    }

    @Test
    @DisplayName("站13-11：最终结果里的结束原因等元数据必须保留（重建消息会抹成正常结束）")
    void appendNoticeKeepsMessageMetadata() {
        LoopGuardMiddleware mw = guard(3, NOTICE);
        Msg reply = Msg.builder().role(MsgRole.ASSISTANT)
                .content(TextBlock.builder().text("已为您查询。").build())
                .metadata(Map.of(io.agentscope.core.message.Msg.METADATA_GENERATE_REASON, "MAX_ITERATIONS"))
                .build();

        List<AgentEvent> out = driveAgent(mw, List.of(
                new ExceedMaxItersEvent("r1", 3, 3),
                new AgentResultEvent(reply)));

        AgentResultEvent result = out.stream()
                .filter(e -> e instanceof AgentResultEvent)
                .map(e -> (AgentResultEvent) e)
                .findFirst()
                .orElseThrow(() -> new AssertionError("应当有最终结果事件"));
        Msg rewritten = result.getResult();
        assertFalse(rewritten.getMetadata().isEmpty(),
                "元数据（框架标的结束原因）必须原样保留 —— 重建消息会把它抹成正常结束");
        assertEquals(reply.getId(), rewritten.getId(), "消息 id 也必须保留");
    }

    private static int indexOfDelta(List<AgentEvent> events, String text) {
        for (int i = 0; i < events.size(); i++) {
            if (events.get(i) instanceof TextBlockDeltaEvent delta
                    && text.equals(delta.getDelta())) {
                return i;
            }
        }
        return -1;
    }

    private static int indexOfEnd(List<AgentEvent> events) {
        for (int i = 0; i < events.size(); i++) {
            if (events.get(i) instanceof TextBlockEndEvent) {
                return i;
            }
        }
        return -1;
    }
}
