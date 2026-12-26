package com.example.mvp.agent.middleware;

import com.example.mvp.agent.middleware.ToolScopeMiddleware;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.event.ModelCallEndEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.message.GenerateReason;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.middleware.ActingInput;
import io.agentscope.core.model.ChatUsage;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.example.mvp.core.trace.TurnTraceCollector;
import com.example.mvp.core.trace.TurnTraceSink;

/**
 * ★ 站 72：轮次级调用链留痕。
 *
 * <p>这几条钉的是<b>「排查问题需要的那几件事真的被记下来了」</b>：
 * 调了哪个工具、参数摘要、状态、耗时、token、结束原因、两套路由结果。</p>
 */
class TurnTraceMiddlewareTest {

    /** 捕获落库内容的假 sink。 */
    static final class CapturingSink implements TurnTraceSink {
        TurnTraceCollector collector;
        boolean failed;

        @Override
        public void save(TurnTraceCollector c) {
            if (failed) {
                throw new IllegalStateException("落库炸了");
            }
            this.collector = c;
        }
    }

    private static RuntimeContext ctx() {
        return RuntimeContext.builder().userId("u1").sessionId("s1").build();
    }

    private static Msg answer(String text, GenerateReason reason) {
        return Msg.builder().role(MsgRole.ASSISTANT).textContent(text).build().withGenerateReason(reason);
    }

    @Test
    @DisplayName("★ 站72-01：工具调用要被记下（工具名 / 参数摘要 / 状态）")
    void toolCallIsRecorded() {
        TurnTraceMiddleware middleware = new TurnTraceMiddleware();
        CapturingSink sink = new CapturingSink();
        middleware.setSink(sink);
        RuntimeContext ctx = ctx();

        middleware.onAgent(null, ctx, new AgentInput(List.of(
                        Msg.builder().role(MsgRole.USER).textContent("我要退款").build())),
                input -> {
                    // 真实链路里 acting 发生在 agent 流内部 ⇒ 这里模拟同样的嵌套
                    middleware.onActing(null, ctx, new ActingInput(List.of(new ToolUseBlock(
                                    "c1", "check_refund_eligibility", Map.of("orderNo", "SO202612220001")))),
                            ai -> Flux.just(new ToolResultEndEvent(
                                    "r1", "c1", "check_refund_eligibility", ToolResultState.SUCCESS)))
                            .blockLast();
                    return Flux.just(new AgentResultEvent(answer("好的。", GenerateReason.MODEL_STOP)));
                }).blockLast();

        TurnTraceCollector c = sink.collector;
        assertNotNull(c, "★ 落库必须发生");
        assertEquals(1, c.toolCalls().size(), "★ 工具调用必须被记下");
        TurnTraceCollector.ToolCall call = c.toolCalls().get(0);
        assertEquals("check_refund_eligibility", call.toolName);
        assertEquals("SUCCESS", call.status);
        assertNotNull(call.costMs, "★ 耗时必须被记下");
    }

    @Test
    @DisplayName("★ 站72-02：★ 入参摘要不得含明文（订单号这种个人信息不进观测表）")
    void argsDigestHasNoPlaintext() {
        TurnTraceMiddleware middleware = new TurnTraceMiddleware();
        CapturingSink sink = new CapturingSink();
        middleware.setSink(sink);
        RuntimeContext ctx = ctx();

        middleware.onAgent(null, ctx, new AgentInput(List.of(
                        Msg.builder().role(MsgRole.USER).textContent("我要退款").build())),
                input -> {
                    middleware.onActing(null, ctx, new ActingInput(List.of(new ToolUseBlock(
                                    "c1", "submit_refund", Map.of("orderNo", "SO202612220001", "reason", "不想要了")))),
                            ai -> Flux.empty()).blockLast();
                    return Flux.empty();
                }).blockLast();

        String digest = sink.collector.toolCalls().get(0).argsDigest;
        assertTrue(digest.contains("orderNo(len="), "摘要要留键名与长度：" + digest);
        assertFalse(digest.contains("SO202612220001"), "★ 摘要不得含参数明文：" + digest);
        assertFalse(digest.contains("不想要了"), "★ 摘要不得含参数明文：" + digest);
    }

    @Test
    @DisplayName("★ 站72-03：token 与模型调用次数要能累加")
    void tokensAreAccumulated() {
        TurnTraceMiddleware middleware = new TurnTraceMiddleware();
        CapturingSink sink = new CapturingSink();
        middleware.setSink(sink);
        RuntimeContext ctx = ctx();

        middleware.onAgent(null, ctx, new AgentInput(List.of(
                        Msg.builder().role(MsgRole.USER).textContent("你好").build())),
                input -> Flux.just(
                        new ModelCallEndEvent("r1", new ChatUsage(120, 30, 0.8)),
                        new ModelCallEndEvent("r2", new ChatUsage(50, 10, 0.4)),
                        new AgentResultEvent(answer("你好。", GenerateReason.MODEL_STOP))))
                .blockLast();

        TurnTraceCollector c = sink.collector;
        assertEquals(2, c.modelCalls());
        assertEquals(170, c.promptTokens());
        assertEquals(40, c.completionTokens());
        assertEquals("MODEL_STOP", c.finishReason());
        assertEquals("你好。", c.answerDigest());
    }

    @Test
    @DisplayName("★ 站72-04：★ 两套路由结果都要记（最终组 vs 规则组 ⇒ 路由差异率的分母）")
    void routingResultsAreRecorded() {
        TurnTraceMiddleware middleware = new TurnTraceMiddleware();
        CapturingSink sink = new CapturingSink();
        middleware.setSink(sink);
        RuntimeContext ctx = ctx();
        ctx.put(ToolScopeMiddleware.CTX_SCOPE, List.of("base", "refund"));
        ctx.put(ToolScopeMiddleware.CTX_RULE_SCOPE, List.of("base", "order", "refund"));

        middleware.onAgent(null, ctx, new AgentInput(List.of(
                        Msg.builder().role(MsgRole.USER).textContent("退款政策").build())),
                input -> Flux.just(new AgentResultEvent(answer("好的。", GenerateReason.MODEL_STOP))))
                .blockLast();

        TurnTraceCollector c = sink.collector;
        assertEquals("base,refund", c.routingGroups(), "★ 最终暴露的组要记");
        assertEquals("base,order,refund", c.ruleGroups(), "★ 规则本会给的组也要记（对比用）");
        assertEquals("rule", c.routingSource());
    }

    @Test
    @DisplayName("★ 站72-05：★ 落库失败不许影响对话（可观测性是锦上添花）")
    void sinkFailureDoesNotBreakTheConversation() {
        TurnTraceMiddleware middleware = new TurnTraceMiddleware();
        CapturingSink sink = new CapturingSink();
        sink.failed = true;
        middleware.setSink(sink);

        List<io.agentscope.core.event.AgentEvent> events = middleware.onAgent(null, ctx(),
                        new AgentInput(List.of(Msg.builder().role(MsgRole.USER).textContent("你好").build())),
                        input -> Flux.just(new AgentResultEvent(answer("你好。", GenerateReason.MODEL_STOP))))
                .collectList().block();

        assertNotNull(events, "★ 对话流必须正常完成");
        assertEquals(1, events.size());
    }

    @Test
    @DisplayName("站72-06：没有落库口（数据源没开）⇒ 只采集不落库，也不报错")
    void withoutSinkNothingIsPersisted() {
        TurnTraceMiddleware middleware = new TurnTraceMiddleware();

        List<io.agentscope.core.event.AgentEvent> events = middleware.onAgent(null, ctx(),
                        new AgentInput(List.of(Msg.builder().role(MsgRole.USER).textContent("你好").build())),
                        input -> Flux.just(new AgentResultEvent(answer("你好。", GenerateReason.MODEL_STOP))))
                .collectList().block();

        assertNotNull(events);
        assertEquals(1, events.size());
    }

    @Test
    @DisplayName("站72-07：工具失败要能算进失败数（模型用托词解释失败时，靠这个对账）")
    void failedToolIsCounted() {
        TurnTraceMiddleware middleware = new TurnTraceMiddleware();
        CapturingSink sink = new CapturingSink();
        middleware.setSink(sink);
        RuntimeContext ctx = ctx();

        middleware.onAgent(null, ctx, new AgentInput(List.of(
                        Msg.builder().role(MsgRole.USER).textContent("我的快递到哪了").build())),
                input -> {
                    middleware.onActing(null, ctx, new ActingInput(List.of(new ToolUseBlock(
                                    "c1", "query_logistics_trace", Map.of("orderNo", "SO1")))),
                            ai -> Flux.just(new ToolResultEndEvent(
                                    "r1", "c1", "query_logistics_trace", ToolResultState.ERROR)))
                            .blockLast();
                    return Flux.just(new AgentResultEvent(answer("查不到。", GenerateReason.MODEL_STOP)));
                }).blockLast();

        assertEquals(1, sink.collector.toolFailures(), "★ 失败的工具必须计入失败数");
        assertEquals("ERROR", sink.collector.toolCalls().get(0).status);
    }

    @Test
    @DisplayName("★ 站90-04：★ 分类器的计数从上下文流到落库对象（★ 它的成本此前完全不可见）")
    void classifierCounterReachesCollector() {
        TurnTraceMiddleware middleware = new TurnTraceMiddleware();
        CapturingSink sink = new CapturingSink();
        middleware.setSink(sink);
        RuntimeContext ctx = ctx();

        middleware.onAgent(null, ctx, new AgentInput(List.of(
                        Msg.builder().role(MsgRole.USER).textContent("我要退款").build())),
                input -> {
                    // ★ 模拟分类器跑过一次（失败 ⇒ 用户白等了一次超时）
                    Object holder = ctx.get(com.example.mvp.agent.AgentContextKeys.CLASSIFIER_COUNTER);
                    assertTrue(holder instanceof com.example.mvp.agent.ClassifierCallCounter,
                            "★ 中间件必须把分类器计数器放进上下文");
                    ((com.example.mvp.agent.ClassifierCallCounter) holder).record(false, 5000);
                    return Flux.just(new AgentResultEvent(answer("好的。", GenerateReason.MODEL_STOP)));
                }).blockLast();

        TurnTraceCollector c = sink.collector;
        assertNotNull(c, "★ 落库必须发生");
        assertEquals(1, c.classifierCalls(), "★ 分类器调用次数必须被记下");
        assertEquals(1, c.classifierFailures(), "★ 失败次数也要记（超时那次是用户白等的时间）");
        assertEquals(5000L, c.classifierTotalMs(), "★ 分类器耗时必须被记下");
    }
}
