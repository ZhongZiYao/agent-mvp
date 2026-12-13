package com.example.mvp.agent;

import com.example.mvp.agent.state.InMemoryAgentStateStore;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.middleware.ActingInput;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.core.middleware.ModelCallInput;
import io.agentscope.core.middleware.ReasoningInput;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import io.agentscope.core.tool.Toolkit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 33：<b>中间件四个钩子到底什么时候被调用</b>（实测，不是读码猜的）。
 *
 * <p>框架的 {@code MiddlewareBase} 有五个钩子，本测试用「间谍中间件」把它们全记下来：</p>
 * <ul>
 *   <li>{@code onAgent} —— 整轮 Agent 的最外层；</li>
 *   <li>{@code onReasoning} —— 每一次「推理」前；</li>
 *   <li>{@code onModelCall} —— 每一次「真正调模型」时；</li>
 *   <li>{@code onActing} —— 每一次「执行工具动作」时；</li>
 *   <li>{@code onSystemPrompt} —— 组装系统提示词时。</li>
 * </ul>
 *
 * <p><b>为什么要钉这条</b>：中间件写错钩子 ⇒ 规则挂错位置（而且<b>不报错</b>），
 * 这类错只有实测能发现。框架的字节码只能告诉我「在哪构建链」，
 * 「一次对话里各被调几次、什么顺序」必须跑出来。</p>
 */
class MiddlewareHookOrderTest {

    /** 探针工具。 */
    public static final class ProbeTools {
        @Tool(name = "probe_lookup", description = "查一条订单")
        public String lookup(@ToolParam(name = "orderId", description = "订单号") String orderId) {
            return "订单 " + orderId + " 已发货";
        }
    }

    /** 先调一次工具、再给答复的模型。 */
    private static final class ScriptedToolModel implements Model {
        @Override
        public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools,
                                         GenerateOptions options) {
            Msg tail = messages.get(messages.size() - 1);
            if (tail.getRole() != MsgRole.TOOL) {
                return Flux.just(ChatResponse.builder()
                        .content(List.of(ToolUseBlock.builder()
                                .id("call_1")
                                .name("probe_lookup")
                                .input(Map.of("orderId", "SO202611250001"))
                                .build()))
                        .build());
            }
            return Flux.just(ChatResponse.builder()
                    .content(List.of(TextBlock.builder().text("订单已发货。").build()))
                    .build());
        }

        @Override
        public String getModelName() {
            return "scripted";
        }
    }

    /** 间谍中间件：把每次钩子调用记进一个列表。 */
    private static final class SpyMiddleware implements MiddlewareBase {
        private final List<String> calls = new ArrayList<>();

        @Override
        public Flux<AgentEvent> onAgent(Agent agent, RuntimeContext context, AgentInput input,
                                        Function<AgentInput, Flux<AgentEvent>> next) {
            calls.add("onAgent:enter");
            return next.apply(input).doOnComplete(() -> calls.add("onAgent:exit"));
        }

        @Override
        public Flux<AgentEvent> onReasoning(Agent agent, RuntimeContext context, ReasoningInput input,
                                           Function<ReasoningInput, Flux<AgentEvent>> next) {
            calls.add("onReasoning");
            return next.apply(input);
        }

        @Override
        public Flux<AgentEvent> onModelCall(Agent agent, RuntimeContext context, ModelCallInput input,
                                           Function<ModelCallInput, Flux<AgentEvent>> next) {
            calls.add("onModelCall");
            return next.apply(input);
        }

        @Override
        public Flux<AgentEvent> onActing(Agent agent, RuntimeContext context, ActingInput input,
                                         Function<ActingInput, Flux<AgentEvent>> next) {
            calls.add("onActing");
            return next.apply(input);
        }

        @Override
        public reactor.core.publisher.Mono<String> onSystemPrompt(Agent agent, RuntimeContext context,
                                                                 String prompt) {
            calls.add("onSystemPrompt");
            return reactor.core.publisher.Mono.just(prompt);
        }
    }

    @Test
    @DisplayName("★ 一次带工具调用的对话：四个钩子各被调几次、什么顺序")
    void hooksAreCalledInWhichOrder() {
        SpyMiddleware spy = new SpyMiddleware();
        Toolkit toolkit = new Toolkit();
        toolkit.registerTool(new ProbeTools());

        ReActAgent agent = ReActAgent.builder()
                .name("hook-probe")
                .description("钩子顺序探针")
                .sysPrompt("你是客服")
                .model(new ScriptedToolModel())
                .toolkit(toolkit)
                .middleware(spy)
                .stateStore(new InMemoryAgentStateStore())
                .defaultSessionId("s1")
                .build();

        agent.call("我的订单 SO202611250001 到哪了？",
                RuntimeContext.builder().userId("u1").sessionId("s1").build()).block();

        List<String> calls = spy.calls;
        System.out.println("[钩子实测] " + calls);

        // ① onAgent 包住整轮：进入一次、退出一次
        assertEquals("onAgent:enter", calls.get(0), "第一个钩子必须是 onAgent 进入");
        assertEquals("onAgent:exit", calls.get(calls.size() - 1), "最后一个钩子必须是 onAgent 退出");

        // ② onSystemPrompt：组装系统提示词时（一次）
        assertEquals(1, calls.stream().filter("onSystemPrompt"::equals).count(),
                "onSystemPrompt 只应被调一次：" + calls);

        // ③ 模型被调了两次（先要工具、后给答复）⇒ onModelCall 两次
        long modelCalls = calls.stream().filter("onModelCall"::equals).count();
        assertEquals(2, modelCalls, "两次模型调用 ⇒ onModelCall 两次：" + calls);

        // ④ 工具执行了一次 ⇒ onActing 一次
        long actingCalls = calls.stream().filter("onActing"::equals).count();
        assertEquals(1, actingCalls, "一次工具执行 ⇒ onActing 一次：" + calls);

        // ⑤ onReasoning 在每次推理前（这里推理两次：一次要工具、一次作答）
        long reasoningCalls = calls.stream().filter("onReasoning"::equals).count();
        assertEquals(2, reasoningCalls, "两次推理 ⇒ onReasoning 两次：" + calls);

        // ⑥ 关键顺序：onActing 必须夹在两次 onModelCall 之间（模型先要工具 → 才执行工具）
        int firstModel = calls.indexOf("onModelCall");
        int acting = calls.indexOf("onActing");
        int lastModel = calls.lastIndexOf("onModelCall");
        assertTrue(firstModel < acting, "工具执行应在第一次模型调用之后：" + calls);
        assertTrue(acting < lastModel, "工具执行应在第二次模型调用之前：" + calls);
    }

    @Test
    @DisplayName("★ 一轮里模型【同时】要两个工具：onActing 只调一次（整批一次）")
    void actingIsCalledOncePerToolBatch() {
        SpyMiddleware spy = new SpyMiddleware();
        Toolkit toolkit = new Toolkit();
        toolkit.registerTool(new ProbeTools());

        ReActAgent agent = ReActAgent.builder()
                .name("hook-probe-batch")
                .description("工具批探针")
                .sysPrompt("你是客服")
                .model(new TwoToolCallModel())
                .toolkit(toolkit)
                .middleware(spy)
                .stateStore(new InMemoryAgentStateStore())
                .defaultSessionId("s2")
                .build();

        agent.call("查两个订单",
                RuntimeContext.builder().userId("u1").sessionId("s2").build()).block();

        List<String> calls = spy.calls;
        System.out.println("[工具批实测] " + calls);

        assertEquals(1, calls.stream().filter("onActing"::equals).count(),
                "两个工具在同一批 ⇒ onActing 只应被调一次：" + calls);
    }

    /** 一次返回两个工具调用的模型。 */
    private static final class TwoToolCallModel implements Model {
        @Override
        public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools,
                                         GenerateOptions options) {
            Msg tail = messages.get(messages.size() - 1);
            if (tail.getRole() != MsgRole.TOOL) {
                return Flux.just(ChatResponse.builder()
                        .content(List.of(
                                ToolUseBlock.builder().id("call_1").name("probe_lookup")
                                        .input(Map.of("orderId", "SO1")).build(),
                                ToolUseBlock.builder().id("call_2").name("probe_lookup")
                                        .input(Map.of("orderId", "SO2")).build()))
                        .build());
            }
            return Flux.just(ChatResponse.builder()
                    .content(List.of(TextBlock.builder().text("两个都查完了。").build()))
                    .build());
        }

        @Override
        public String getModelName() {
            return "two-tool-calls";
        }
    }
}
