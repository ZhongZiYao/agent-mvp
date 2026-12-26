package com.example.mvp.agent.middleware;

import com.example.mvp.agent.MvpAgentFactory;
import com.example.mvp.agent.MvpGovernanceAssembler;
import com.example.mvp.agent.MvpTestFixtures;
import com.example.mvp.agent.state.InMemoryAgentStateStore;

import com.example.mvp.agent.config.AgentProperties;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.middleware.ActingInput;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 13：<b>框架事实门禁</b> —— 循环守卫依赖的两条框架行为。
 *
 * <p><b>为什么这两条要用测试钉住</b>：循环守卫的「跨迭代累计」完全建立在它们之上 ——
 * 一旦框架升级改了这两条，守卫会<b>静默退化成「每轮各自数」</b>（于是永远报不出循环），
 * <b>而且不会报任何错</b>。这正是「框架事实必须固化」的理由，与站 4 的
 * {@code EventStreamShapeTest} 同一思路。</p>
 *
 * <h3>事实一：{@code onActing} 每轮迭代调一次</h3>
 * <p>实测（agentscope-core 2.0.5）：模型每轮都要工具时，{@code onActing} 被调用
 * <b>与迭代次数相同</b>的次数，每次带当轮的那一批工具调用。</p>
 *
 * <h3>事实二：各轮拿到的是<b>同一个</b> {@link RuntimeContext} 实例</h3>
 * <p>所以 {@code ctx.put(key, value)} 写进去的东西<b>后续迭代都能读到</b> ——
 * 这就是「本轮对话共享状态」的落点（框架的 {@code RuntimeContext} 每轮对话一份）。</p>
 *
 * <p>⚠️ 顺带钉住一条<b>反直觉</b>的事实：模型<b>复用同一个 {@code tool_call_id}</b> 时，
 * 框架<b>只执行一次</b>该工具（后续同 id 的调用不再产生工具结果）。
 * 所以造「死循环」场景必须让每轮用<b>不同的 id</b>，否则测的其实不是循环。</p>
 */
class GuardEventProbeTest {

    /** 总是请求同一个工具的模型；每轮用不同的 tool_call_id。 */
    private static final class AlwaysToolModel implements Model {
        private int seq = 0;

        @Override
        public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools,
                                         GenerateOptions options) {
            return Flux.just(ChatResponse.builder()
                    .content(List.of(ToolUseBlock.builder()
                            .id("call_" + (++seq))
                            .name("query_order_status")
                            .input(Map.of("orderId", "SO202611250001"))
                            .build()))
                    .build());
        }

        @Override
        public String getModelName() {
            return "always-tool";
        }
    }

    /** 只用来调文本的模型（让框架的收尾回复有正文）。 */
    private static final class TextModel implements Model {
        @Override
        public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools,
                                         GenerateOptions options) {
            return Flux.just(ChatResponse.builder()
                    .content(List.of(TextBlock.builder().text("好的。").build()))
                    .build());
        }

        @Override
        public String getModelName() {
            return "text";
        }
    }

    /** 记录 {@code onActing} 的调用次数与它拿到的 ctx。 */
    private static final class ActingSpy implements MiddlewareBase {
        private final List<RuntimeContext> contexts = new ArrayList<>();
        private final List<Integer> callCounts = new ArrayList<>();

        @Override
        public int order() {
            return 117;
        }

        @Override
        public Flux<AgentEvent> onActing(Agent agent, RuntimeContext ctx, ActingInput input,
                                         Function<ActingInput, Flux<AgentEvent>> next) {
            contexts.add(ctx);
            callCounts.add(input == null || input.toolCalls() == null ? 0 : input.toolCalls().size());
            return next.apply(input);
        }
    }

    @Test
    @DisplayName("站13-01：onActing 每轮迭代调一次，且每次拿到的都是同一个 RuntimeContext")
    void onActingIsCalledPerIterationWithTheSameContext() {
        ActingSpy spy = new ActingSpy();
        ReActAgent agent = buildAgent(new AlwaysToolModel(), spy, 3);

        List<AgentEvent> events = agent.streamEvents("我的订单 SO202611250001 到哪了？",
                        RuntimeContext.builder().userId("u1").sessionId("u1-s").build())
                .collectList()
                .block();
        assertNotNull(events);

        assertEquals(3, spy.callCounts.size(),
                "onActing 应当与迭代次数同频（3 轮迭代 ⇒ 3 次 onActing），实际: " + spy.callCounts);
        for (Integer n : spy.callCounts) {
            assertEquals(1, n, "每轮带的是当轮的那一批工具调用");
        }
        RuntimeContext first = spy.contexts.get(0);
        assertNotNull(first);
        for (RuntimeContext ctx : spy.contexts) {
            assertSame(first, ctx,
                    "各轮必须拿到同一个 RuntimeContext 实例 —— 否则跨迭代累计会静默失效");
        }
    }

    @Test
    @DisplayName("站13-02：RuntimeContext 的 put/get 跨迭代可见 —— 循环守卫的状态就放这里")
    void runtimeContextCarriesStateAcrossIterations() {
        ActingSpy spy = new ActingSpy();
        ReActAgent agent = buildAgent(new AlwaysToolModel(), spy, 3);

        agent.streamEvents("我的订单 SO202611250001 到哪了？",
                        RuntimeContext.builder().userId("u1").sessionId("u1-s").build())
                .collectList()
                .block();

        RuntimeContext ctx = spy.contexts.get(0);
        // 守卫自己往 ctx 里放的状态
        Object guardState = ctx.get("mvp.loop-guard.state");
        assertNotNull(guardState,
                "循环守卫必须把本轮状态放进 RuntimeContext，否则跨迭代累计无从谈起");
        assertTrue(ctx.getExtra().containsKey("mvp.loop-guard.state"),
                "状态键应当出现在 ctx 的 extras 里");
    }

    @Test
    @DisplayName("站13-03：模型复用同一个 tool_call_id 时，框架只执行一次该工具")
    void sameToolCallIdIsExecutedOnlyOnce() {
        ActingSpy spy = new ActingSpy();
        // 每次都用同一个 id
        Model sameIdModel = new Model() {
            @Override
            public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools,
                                             GenerateOptions options) {
                return Flux.just(ChatResponse.builder()
                        .content(List.of(ToolUseBlock.builder()
                                .id("call_fixed")
                                .name("query_order_status")
                                .input(Map.of("orderId", "SO202611250001"))
                                .build()))
                        .build());
            }

            @Override
            public String getModelName() {
                return "same-id";
            }
        };
        ReActAgent agent = buildAgent(sameIdModel, spy, 3);

        agent.streamEvents("我的订单 SO202611250001 到哪了？",
                        RuntimeContext.builder().userId("u1").sessionId("u1-s").build())
                .collectList()
                .block();

        assertEquals(1, spy.callCounts.size(),
                "同一个 tool_call_id 不会被重复执行 —— 造死循环场景必须每轮换 id");
    }

    /**
     * 造一个带治理链的 Agent —— <b>必须走 {@code governance.applyTo}</b>，
     * 否则治理件根本不在链上（这一条本身就是站 3 的教训）。
     */
    private static ReActAgent buildAgent(Model model, MiddlewareBase extra, int maxIters) {
        AgentProperties props = new AgentProperties(
                maxIters, 2, 5, 60, 500, 2.0d, false, "OVERWRITE", "DEFAULT", List.of(), null);
        MvpGovernanceAssembler governance = MvpTestFixtures.governance(props);
        ReActAgent.Builder builder = ReActAgent.builder()
                .name("guard-facts")
                .sysPrompt("test")
                .model(model)
                .maxIters(maxIters)
                .toolkit(new MvpAgentFactory(new TextModel(), props, governance,
                        new InMemoryAgentStateStore()).buildToolkit())
                .middleware(extra);
        governance.applyTo(builder);
        return builder.build();
    }
}
