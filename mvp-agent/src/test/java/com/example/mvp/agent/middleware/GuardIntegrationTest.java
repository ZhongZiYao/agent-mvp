package com.example.mvp.agent.middleware;

import com.example.mvp.agent.MvpGovernanceAssembler;
import com.example.mvp.agent.MvpTestFixtures;
import com.example.mvp.agent.stream.OutboundFilter;

import com.example.mvp.agent.config.AgentProperties;
import com.example.mvp.agent.config.GuardProperties;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolUseBlock;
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
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 13：<b>两个守卫在真实 Agent 链路上的验收</b>。
 *
 * <p><b>为什么单测之外还要这一层</b>：站 3 挖出的那个洞就是「能力只接在了被测试的那条路上」——
 * 单测全绿、真实链路照常裸奔。<b>这里全部走真实的 {@link ReActAgent}</b>
 * （真中间件链 + 真框架装配 + 真工具执行），只有模型是脚本化的假模型
 * （<b>不联网、不烧 token</b>）。</p>
 *
 * <p><b>四条验收</b>：</p>
 * <ol>
 *   <li>工具护栏的改写<b>真的落到了工具手上</b>（不是只改了日志）；</li>
 *   <li>循环守卫在真实链路里<b>真的能数到阈值</b>；</li>
 *   <li>轮次耗尽时<b>流式出口</b>的用户看得到去向说明；</li>
 *   <li>轮次耗尽时<b>同步出口</b>的用户也看得到去向说明。</li>
 * </ol>
 */
class GuardIntegrationTest {

    private static final String NOTICE = "【系统提示：本轮已达上限】";

    /** 记录工具真实收到的订单号。 */
    private static final class RecordingTools {
        private final List<String> received = Collections.synchronizedList(new ArrayList<>());

        @Tool(name = "query_order_status", description = "根据订单号查询订单的当前状态")
        public String queryOrderStatus(
                @ToolParam(name = "orderId", description = "订单号，形如 SO202611250001") String orderId) {
            received.add(orderId);
            return "订单 " + orderId + "：已发货。";
        }
    }

    /** 每次都请求同一个工具的模型；每轮用不同的 tool_call_id（否则框架只执行一次）。 */
    private static class RepeatToolModel implements Model {
        private int seq = 0;
        private final String orderId;

        private RepeatToolModel(String orderId) {
            this.orderId = orderId;
        }

        @Override
        public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools,
                                         GenerateOptions options) {
            return Flux.just(ChatResponse.builder()
                    .content(List.of(ToolUseBlock.builder()
                            .id("call_" + (++seq))
                            .name("query_order_status")
                            .input(Map.of("orderId", orderId))
                            .build()))
                    .build());
        }

        @Override
        public String getModelName() {
            return "repeat-tool";
        }

        /** 已经调用过几次模型（脚本用它决定「这一轮要不要工具」）。 */
        int calls() {
            return seq;
        }
    }

    /** 前 N 轮要工具，之后给一段文本（模拟框架在轮次耗尽后的收尾回复）。 */
    private static final class RepeatThenTextModel extends RepeatToolModel {
        private final int toolRounds;
        private int callNo = 0;

        private RepeatThenTextModel(int toolRounds) {
            super("SO202611250001");
            this.toolRounds = toolRounds;
        }

        @Override
        public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools,
                                         GenerateOptions options) {
            // ⚠️ 用自己的计数器：父类的 seq 是「工具调用序号」，不是「模型调用序号」。
            //    框架在轮次耗尽后会<b>再调一次模型</b>生成收尾回复，那一次才该给文本。
            if (++callNo <= toolRounds) {
                return super.stream(messages, tools, options);
            }
            return Flux.just(ChatResponse.builder()
                    .content(List.of(TextBlock.builder().text("抱歉，本次查询没能完成。").build()))
                    .build());
        }
    }

    /** 先说一句再调工具的模型：制造「本轮已经流出过正文」的场景。 */
    private static final class SpeakThenToolModel implements Model {
        private int callNo = 0;
        /** 记录第二次模型调用收到的消息（用来验证那段正文去哪了）。 */
        private List<Msg> secondCallMessages = List.of();

        @Override
        public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools,
                                         GenerateOptions options) {
            callNo++;
            if (callNo == 2) {
                secondCallMessages = List.copyOf(messages);
            }
            if (callNo > 3) {
                // 轮次耗尽后的收尾回复
                return Flux.just(ChatResponse.builder()
                        .content(List.of(TextBlock.builder().text("抱歉，本次查询没能完成。").build()))
                        .build());
            }
            List<io.agentscope.core.message.ContentBlock> blocks = new ArrayList<>();
            if (callNo == 1) {
                // 第一轮先说一句 —— 于是本轮「模型说了话」
                blocks.add(TextBlock.builder().text("好的，我帮您查一下。").build());
            }
            blocks.add(ToolUseBlock.builder()
                    .id("call_" + callNo)
                    .name("query_order_status")
                    .input(Map.of("orderId", "SO202611250001"))
                    .build());
            return Flux.just(ChatResponse.builder().content(blocks).build());
        }

        @Override
        public String getModelName() {
            return "speak-then-tool";
        }
    }

    /** 造一个带治理链的 Agent。 */
    private static ReActAgent agent(Model model, Toolkit toolkit, int maxIters,
                                    GuardProperties guardProps) {
        AgentProperties props = new AgentProperties(
                maxIters, 2, 5, 60, 500, 2.0d, false, "OVERWRITE", "DEFAULT", List.of(), null);
        MvpGovernanceAssembler governance = MvpTestFixtures.governance(props, guardProps);
        ReActAgent.Builder builder = ReActAgent.builder()
                .name("guard-integration")
                .sysPrompt("你是电商客服助手")
                .model(model)
                .maxIters(maxIters)
                .toolkit(toolkit);
        governance.applyTo(builder);
        return builder.build();
    }

    private static Toolkit toolkit(RecordingTools tools) {
        Toolkit toolkit = new Toolkit();
        toolkit.registerTool(tools);
        return toolkit;
    }

    private static GuardProperties guardProps() {
        return MvpTestFixtures.guardPropsWithNotice(NOTICE);
    }

    private static RuntimeContext ctx() {
        return RuntimeContext.builder().userId("u1").sessionId("u1-s").build();
    }

    // ------------------------------------------------------------------

    @Test
    @DisplayName("站13-21：破坏性入参 —— 工具真正收到的是占位符（改写落到了工具手上）")
    void destructiveArgumentNeverReachesTheTool() {
        RecordingTools tools = new RecordingTools();
        ReActAgent agent = agent(new RepeatToolModel("SO1'; DROP TABLE cs_order; --"),
                toolkit(tools), 2, guardProps());

        agent.call("查一下订单 SO1'; DROP TABLE cs_order; -- 的状态", ctx()).block();

        assertTrue(!tools.received.isEmpty(), "工具应当被调用过，实际: " + tools.received);
        for (String got : tools.received) {
            assertEquals(ToolGuardMiddleware.DESTRUCTIVE_PLACEHOLDER, got,
                    "工具真正收到的必须是占位符 —— 这条断言验的是「改写真的生效」，不是「日志打了」");
        }
    }

    @Test
    @DisplayName("站13-22：真实链路里同一工具同一参数连调 3 次 —— 循环守卫恰好告警一次")
    void loopGuardFiresOnRealAgentChain() {
        RecordingTools tools = new RecordingTools();
        AgentProperties props = MvpTestFixtures.props();
        MvpGovernanceAssembler governance = MvpTestFixtures.governance(props, guardProps());
        ReActAgent.Builder builder = ReActAgent.builder()
                .name("guard-loop")
                .sysPrompt("你是电商客服助手")
                .model(new RepeatToolModel("SO202611250001"))
                .maxIters(3)
                .toolkit(toolkit(tools));
        governance.applyTo(builder);
        ReActAgent agent = builder.build();

        agent.call("查一下订单 SO202611250001 的状态", ctx()).block();

        assertEquals(3, tools.received.size(),
                "模型应当真的调了 3 次工具，实际: " + tools.received);
        assertEquals(1, governance.loopGuard().repeatedWarnings(),
                "循环守卫必须在真实链路里数到阈值并告警一次");
        assertEquals(1, governance.loopGuard().exhaustedCount(),
                "轮次耗尽也要记一次");
    }

    @Test
    @DisplayName("站13-23：轮次耗尽 —— 流式出口的用户看得到去向说明")
    void exhaustedNoticeReachesStreamingUser() {
        RecordingTools tools = new RecordingTools();
        ReActAgent agent = agent(new RepeatThenTextModel(3), toolkit(tools), 3, guardProps());

        List<String> chunks = OutboundFilter.textDeltas(
                        agent.streamEvents("查一下订单 SO202611250001 的状态", ctx()))
                .collectList()
                .block();
        assertNotNull(chunks);

        String visible = String.join("", chunks);
        assertTrue(visible.contains("抱歉，本次查询没能完成。"),
                "收尾回复应当照常给用户，实际: " + visible);
        assertTrue(visible.contains(NOTICE),
                "★ 流式出口的用户必须看得到去向说明 —— 只补在最终结果上是不够的（流式用户不看最终结果），实际: " + visible);
    }

    @Test
    @DisplayName("站13-24：轮次耗尽 —— 同步出口的用户也看得到去向说明")
    void exhaustedNoticeReachesSyncUser() {
        RecordingTools tools = new RecordingTools();
        ReActAgent agent = agent(new RepeatThenTextModel(3), toolkit(tools), 3, guardProps());

        Msg reply = agent.call("查一下订单 SO202611250001 的状态", ctx()).block();
        assertNotNull(reply);

        assertTrue(reply.getTextContent().contains(NOTICE),
                "★ 同步出口只看最终结果，说明必须在这里，实际: " + reply.getTextContent());
    }

    @Test
    @DisplayName("站13-31：轮次耗尽 —— 流式用户看到的是「收尾回复 + 说明」，说明恰好出现一次")
    void exhaustedNoticeAppearsExactlyOnceOnTheStreamPath() {
        RecordingTools tools = new RecordingTools();
        SpeakThenToolModel model = new SpeakThenToolModel();
        ReActAgent agent = agent(model, toolkit(tools), 3, guardProps());

        List<String> chunks = OutboundFilter.textDeltas(
                        agent.streamEvents("查一下订单 SO202611250001 的状态", ctx()))
                .collectList()
                .block();
        assertNotNull(chunks);

        String visible = String.join("", chunks);
        assertTrue(visible.contains("抱歉，本次查询没能完成。"),
                "轮次耗尽后框架会再调一次模型生成收尾回复，用户应当看到它，实际: " + visible);
        assertEquals(1, occurrences(visible, NOTICE),
                "说明必须恰好出现一次（既不能漏、也不能在两条路上各来一次），实际: " + visible);

        // ★ 站 16 修正了站 13 的「事实 E」：
        //   站 13 观察到「混合回复里的那段正文不会流给用户」，
        //   当时以为那是框架的固有行为 —— **其实是我们自己挂的
        //   FinalAnswerFilterMiddleware 造成的**（它缓冲推理阶段的文本块，整轮结束才放）。
        //   站 16 把它摘掉（默认关）⇒ 那段正文**会**流给用户了，
        //   而且这正是「逐字可见」的一部分（用户能看到助手在查）。
        assertTrue(visible.contains("好的，我帮您查一下。"),
                "★ 混合回复里的那段正文现在应当流给用户（站 16 摘掉 FinalAnswerFilter 之后），实际: " + visible);
        String assistantTurn = model.secondCallMessages.stream()
                .map(Msg::getTextContent)
                .filter(t -> t != null && t.contains("好的，我帮您查一下。"))
                .findFirst()
                .orElse("");
        assertTrue(!assistantTurn.isEmpty(),
                "但它必须留在 assistant 消息里 —— 模型下一轮要看得见它，实际: "
                        + model.secondCallMessages);
    }

    /** 子串出现次数。 */
    private static int occurrences(String text, String needle) {
        if (text == null || needle == null || needle.isEmpty()) {
            return 0;
        }
        int count = 0;
        int idx = text.indexOf(needle);
        while (idx >= 0) {
            count++;
            idx = text.indexOf(needle, idx + needle.length());
        }
        return count;
    }

    /**
     * 站 13 事实 F：<b>参数校验驳回的重复调用【照样会被计数】</b>。
     *
     * <p>「模型反复传错参数」是死循环里最典型的一类。这里实测到：
     * 框架的 schema 校验虽然把工具调用<b>驳回</b>了（工具一次都没执行），
     * 但 {@code onActing} 段<b>已经走过</b> ⇒ 循环守卫看得见它。
     * <br>⚠️ 这条是「先查再信」：如果不实测，很可能误以为「校验在 acting 之前 ⇒ 整个守卫失效」。</p>
     */
    @Test
    @DisplayName("站13-32：模型反复传错参数 —— 工具一次没执行，但循环守卫照样数到了")
    void repeatedlyInvalidParametersAreStillCounted() {
        RecordingTools tools = new RecordingTools();
        // 每次都用一个【非法的参数名】⇒ 框架的 schema 校验会驳回这次调用
        Model badParamModel = new Model() {
            private int seq = 0;

            @Override
            public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools,
                                             GenerateOptions options) {
                return Flux.just(ChatResponse.builder()
                        .content(List.of(ToolUseBlock.builder()
                                .id("call_" + (++seq))
                                .name("query_order_status")
                                // 键名错 ⇒ 参数校验失败 ⇒ 工具不会执行
                                .input(Map.of("wrongKey", "SO202611250001"))
                                .build()))
                        .build());
            }

            @Override
            public String getModelName() {
                return "bad-param";
            }
        };
        AgentProperties props = MvpTestFixtures.props();
        MvpGovernanceAssembler governance = MvpTestFixtures.governance(props, guardProps());
        ReActAgent.Builder builder = ReActAgent.builder()
                .name("guard-bad-param")
                .sysPrompt("你是电商客服助手")
                .model(badParamModel)
                .maxIters(3)
                .toolkit(toolkit(tools));
        governance.applyTo(builder);
        ReActAgent agent = builder.build();

        agent.call("查一下订单 SO202611250001 的状态", ctx()).block();

        assertTrue(tools.received.isEmpty(),
                "参数非法时工具根本不该被执行，实际: " + tools.received);
        assertEquals(1, governance.loopGuard().repeatedWarnings(),
                "★ 反复传错参数这类死循环【必须】被计数 —— 参数校验驳回不会让守卫失明");
    }
}
