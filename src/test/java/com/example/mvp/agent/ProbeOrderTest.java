package com.example.mvp.agent;

import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.core.middleware.ReasoningInput;
import io.agentscope.core.tool.Toolkit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 74：<b>框架钩子的执行顺序与 ctx 共享</b>（本文件从「探针」升级成「门禁」）。
 *
 * <p><b>为什么这条要钉住</b>：站 74 要在 {@code onSystemPrompt} 里按
 * <b>当轮激活组</b>重写提示词里的工具清单。
 * 而那要求两件事成立：</p>
 * <ol>
 *   <li>{@code onAgent}（算路由）必须<b>先于</b> {@code onSystemPrompt}（改提示词）；</li>
 *   <li>两个钩子必须拿到<b>同一个</b> {@code RuntimeContext}
 *       —— 否则 {@code onAgent} 算好的 scope 传不过去。</li>
 * </ol>
 * <p>这两条都是<b>框架行为</b>，不是本项目的约定 ⇒ 框架升级可能悄悄改掉 ⇒ 必须有测试守着。</p>
 *
 * <p>★ 实测结论（2026-12-22，agentscope-java 2.0.5）：
 * 执行顺序 {@code onAgent → onSystemPrompt → onReasoning}，三个钩子共用同一个 ctx 实例。</p>
 */
class ProbeOrderTest {

    /** 钩子执行顺序记录 + ctx 身份记录。 */
    static final class Recorder {
        final List<String> order = new ArrayList<>();
        final List<RuntimeContext> ctxs = new ArrayList<>();
        final List<String> seenInSystemPrompt = new ArrayList<>();

        boolean sameCtx() {
            return !ctxs.isEmpty() && ctxs.stream().distinct().count() == 1;
        }
    }

    /** 挂一个探针中间件，记录三个钩子的执行顺序、ctx 身份与 ctx 里的值。 */
    static Recorder record(Recorder recorder, String key, String value) {
        MiddlewareBase probe = new MiddlewareBase() {
            @Override
            public reactor.core.publisher.Mono<String> onSystemPrompt(Agent agent, RuntimeContext ctx, String prompt) {
                recorder.order.add("onSystemPrompt");
                recorder.ctxs.add(ctx);
                recorder.seenInSystemPrompt.add(ctx == null ? null : ctx.get(key, String.class));
                return reactor.core.publisher.Mono.just(prompt);
            }

            @Override
            public reactor.core.publisher.Flux<AgentEvent> onAgent(Agent agent, RuntimeContext ctx, AgentInput input,
                                                                   Function<AgentInput, reactor.core.publisher.Flux<AgentEvent>> next) {
                recorder.order.add("onAgent");
                recorder.ctxs.add(ctx);
                if (ctx != null) {
                    ctx.put(key, value);
                }
                return next.apply(input);
            }

            @Override
            public reactor.core.publisher.Flux<AgentEvent> onReasoning(Agent agent, RuntimeContext ctx, ReasoningInput input,
                                                                      Function<ReasoningInput, reactor.core.publisher.Flux<AgentEvent>> next) {
                recorder.order.add("onReasoning");
                recorder.ctxs.add(ctx);
                return next.apply(input);
            }
        };
        ReActAgent.Builder builder = ReActAgent.builder()
                .name("hook-probe")
                .sysPrompt("SYSTEM")
                .model(new MvpTestFixtures.CapturingModel())
                .toolkit(new Toolkit());
        builder.middleware(probe);
        ReActAgent agent = builder.build();
        RuntimeContext ctx = RuntimeContext.builder().userId("u1").sessionId("s1").build();
        agent.call("我要退款", ctx).block();
        return recorder;
    }

    @Test
    @DisplayName("★ 站74-01：★ onAgent 必须先于 onSystemPrompt（站 74 的前提）")
    void onAgentRunsBeforeSystemPrompt() {
        Recorder recorder = record(new Recorder(), "k", "v");
        assertEquals(List.of("onAgent", "onSystemPrompt", "onReasoning"), recorder.order,
                "★ 执行顺序变了 ⇒ 站 74 的「在 onSystemPrompt 里用 onAgent 算好的 scope」就不成立");
    }

    @Test
    @DisplayName("★ 站74-02：★ 三个钩子共用同一个 RuntimeContext（否则 scope 传不过去）")
    void allHooksShareSameContext() {
        Recorder recorder = record(new Recorder(), "k", "v");
        assertTrue(recorder.sameCtx(),
                "★ 三个钩子的 ctx 不是同一个实例 ⇒ 站 74 的前提不成立");
    }

    @Test
    @DisplayName("★ 站74-03：★ onSystemPrompt 能读到 onAgent 写进 ctx 的值")
    void systemPromptSeesValueWrittenByOnAgent() {
        Recorder recorder = record(new Recorder(), "mvp.probe.key", "scope-value");
        assertEquals("scope-value", recorder.seenInSystemPrompt.get(0),
                "★ onSystemPrompt 读不到 onAgent 写的东西 ⇒ 站 74 的传值路径断了");
    }
}
