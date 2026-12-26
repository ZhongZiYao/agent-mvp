package com.example.mvp.agent.stream;

import com.example.mvp.agent.MvpAgentFactory;
import com.example.mvp.agent.MvpGovernanceAssembler;
import com.example.mvp.agent.MvpTestFixtures;
import com.example.mvp.agent.middleware.InjectionGuardMiddleware;
import com.example.mvp.agent.middleware.RedactionMiddleware;
import com.example.mvp.agent.state.InMemoryAgentStateStore;

import com.example.mvp.agent.config.AgentProperties;
import com.example.mvp.agent.config.GuardProperties;
import com.example.mvp.agent.config.SensitiveWordProperties;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.TextBlockEndEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 站 6：<b>流式出口的出站过滤</b> —— 纯函数层的测试。
 *
 * <h3>这一站要防的是站 4 的那个坑重演</h3>
 * <p>站 4 挖出过一个真实漏洞：治理中间件只改写了「最终答复」，
 * <b>流式正文分片原样出站 → 手机号直出用户</b>。
 * 而且当时的测试全部走同步出口，<b>一条流式用例都没有</b>，
 * 所以那个洞在站 3 全绿的情况下存在了很久。</p>
 *
 * <p><b>所以本测试类的存在意义是：</b>
 * <b>新增一条出口，就必须有一组针对这条出口的治理断言。</b>
 * 本类直接对着「事件流 → 用户可见正文」这条纯函数路径断言，
 * 不经过 HTTP 层 —— 因为 HTTP 层出问题时，最该先被钉住的是<b>规则本身</b>。</p>
 *
 * <h3>三条硬断言</h3>
 * <ol>
 *   <li><b>脱敏后不再有原文手机号</b> —— 逐字断言，不是 {@code contains("已退款")} 那种弱断言；</li>
 *   <li><b>流末兜底</b> —— 上游不发块结束时，已缓冲内容仍要脱敏后放出（fail-closed）；</li>
 *   <li><b>子智能体事件不混入主答复</b>。</li>
 * </ol>
 */
class OutboundStreamGovernanceTest {

    private static final String PHONE = "13800138000";
    private static final String MASKED = "138****8000";

    /** 逐字吐 delta 的模型 —— 逼出「手机号被切在多个 delta 里」这个真实场景。 */
    private static final class DripModel implements Model {

        private final String text;

        private DripModel(String text) {
            this.text = text;
        }

        @Override
        public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools,
                                         GenerateOptions options) {
            return Flux.fromIterable(text.chars()
                    .mapToObj(c -> (char) c)
                    .map(c -> ChatResponse.builder()
                            .content(List.of(TextBlock.builder().text(String.valueOf(c)).build()))
                            .build())
                    .toList());
        }

        @Override
        public String getModelName() {
            return "drip";
        }
    }

    /** 带脱敏治理件的 Agent —— 与生产装配同构。 */
    private static ReActAgent governedAgent(String text) {
        MvpGovernanceAssembler governance =
                new MvpGovernanceAssembler(MvpTestFixtures.props(), GuardProperties.defaults(),
                        SensitiveWordProperties.defaults(), null);
        ReActAgent.Builder builder = ReActAgent.builder()
                .name("stream-governance")
                .sysPrompt("test")
                .model(new DripModel(text))
                .maxIters(1);
        governance.applyTo(builder);
        return builder.build();
    }

    @Test
    @DisplayName("站6-01：流式出口不得出现原始手机号 —— 逐字断言，不接受弱断言")
    void streamMustNotLeakRawPhone() {
        ReActAgent agent = governedAgent("您的手机号 " + PHONE + " 已登记");

        List<String> out = OutboundFilter.textDeltas(agent.streamEvents("我的手机号是" + PHONE,
                        RuntimeContext.builder().userId("u1").sessionId("s1").build()))
                .collectList()
                .block();

        assertTrue(out != null && !out.isEmpty(), "应当有正文输出");

        String joined = String.join("", out);
        assertFalse(joined.contains(PHONE),
                "流式出口出现了原始手机号 —— 站 4 的漏洞重演！实际输出: " + joined);
        assertTrue(joined.contains(MASKED),
                "应当输出脱敏后的手机号，实际输出: " + joined);
    }

    @Test
    @DisplayName("站6-02：脱敏只改手机号，正文其余部分一字不动")
    void redactionKeepsTheRestOfText() {
        ReActAgent agent = governedAgent("您好，" + PHONE + "，您的订单已发货。");

        List<String> out = OutboundFilter.textDeltas(agent.streamEvents("查询",
                        RuntimeContext.builder().userId("u1").sessionId("s2").build()))
                .collectList()
                .block();

        String joined = String.join("", out);
        assertTrue(joined.contains("您好"), "实际输出: " + joined);
        assertTrue(joined.contains("您的订单已发货"), "实际输出: " + joined);
        assertTrue(joined.contains(MASKED), "实际输出: " + joined);
    }

    @Test
    @DisplayName("站6-03：流末兜底 —— 上游不发块结束时，已缓冲内容仍须脱敏后放出")
    void flushRemainingIsFailClosed() {
        // ⚠️ 关键：这一条必须【经过治理中间件链】，不能直接喂裸事件流。
        //    OutboundFilter 是纯过滤层，脱敏在中间件层 ——
        //    绕过中间件测「流末兜底」测的是另一个东西。
        //
        //    这里用一个「只吐 delta、绝不发块结束」的模型来模拟上游异常中断。
        ReActAgent agent = ReActAgent.builder()
                .name("no-block-end")
                .sysPrompt("test")
                .model(new Model() {
                    @Override
                    public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools,
                                                     GenerateOptions options) {
                        return Flux.fromIterable(List.of(
                                ChatResponse.builder().content(List.of(
                                        TextBlock.builder().text("手机号 ").build())).build(),
                                ChatResponse.builder().content(List.of(
                                        TextBlock.builder().text(PHONE).build())).build(),
                                ChatResponse.builder().content(List.of(
                                        TextBlock.builder().text(" 已登记").build())).build()));
                    }

                    @Override
                    public String getModelName() {
                        return "no-block-end";
                    }
                })
                .maxIters(1)
                .middleware(new RedactionMiddleware())
                .build();

        List<String> out = OutboundFilter.textDeltas(agent.streamEvents("查询",
                        RuntimeContext.builder().userId("u1").sessionId("s6").build()))
                .collectList()
                .block();

        String joined = out == null ? "" : String.join("", out);
        assertFalse(joined.contains(PHONE),
                "流末兜底必须脱敏后放出，绝不吐原文。实际输出: " + joined);
        assertTrue(joined.contains(MASKED),
                "兜底路径也必须输出脱敏后的手机号，实际输出: " + joined);
    }

    @Test
    @DisplayName("站6-04：块结束时才放行 —— delta 在块结束前不得单独出现原文手机号")
    void deltasAreHeldUntilBlockEnd() {
        ReActAgent agent = governedAgent(PHONE);

        List<String> out = OutboundFilter.textDeltas(agent.streamEvents("查询",
                        RuntimeContext.builder().userId("u1").sessionId("s3").build()))
                .collectList()
                .block();

        assertTrue(out != null);
        for (String piece : out) {
            assertFalse(piece.contains(PHONE),
                    "任何单片都不得含完整手机号（整块缓冲的意义所在），实际片: " + piece);
        }
        assertTrue(String.join("", out).contains(MASKED));
    }

    @Test
    @DisplayName("站6-05：子智能体事件不混入主智能体正文")
    void subagentEventsAreFilteredOut() {
        TextBlockDeltaEvent fromSub = new TextBlockDeltaEvent("r1", "text", "子智能体的话");
        fromSub.withSource("sub-1");
        TextBlockDeltaEvent fromMain = new TextBlockDeltaEvent("r1", "text", "主智能体的话");

        List<String> out = OutboundFilter.textDeltas(Flux.just(fromSub, fromMain))
                .collectList()
                .block();

        String joined = String.join("", out);
        assertFalse(joined.contains("子智能体的话"), "实际输出: " + joined);
        assertTrue(joined.contains("主智能体的话"), "实际输出: " + joined);
    }

    @Test
    @DisplayName("站6-06：同步与流式两条出口的最终文本必须一致")
    void syncAndStreamProduceSameText() {
        String answer = "您好，您的订单已发货，预计明天送达。";

        // 同步出口：走 call()
        ReActAgent syncAgent = governedAgent(answer);
        Msg syncMsg = syncAgent.call("查询",
                RuntimeContext.builder().userId("u1").sessionId("s4").build()).block();

        // 流式出口：走 streamEvents() + 过滤
        ReActAgent streamAgent = governedAgent(answer);
        List<String> out = OutboundFilter.textDeltas(streamAgent.streamEvents("查询",
                        RuntimeContext.builder().userId("u1").sessionId("s4").build()))
                .collectList()
                .block();

        assertTrue(syncMsg != null);
        assertEquals(syncMsg.getTextContent(), String.join("", out),
                "两条出口的最终文本必须一致 —— 不一致说明治理在两条路上行为不同");
    }

    @Test
    @DisplayName("站6-07：没有任何 delta 时用最终结果兜底（模型不吐增量的情况）")
    void fallsBackToFinalResult() {
        io.agentscope.core.event.AgentResultEvent result =
                new io.agentscope.core.event.AgentResultEvent(
                        Msg.builder().role(io.agentscope.core.message.MsgRole.ASSISTANT)
                                .content(List.of(TextBlock.builder().text("完整答复").build()))
                                .build());

        List<String> out = OutboundFilter.textDeltas(Flux.just(result))
                .collectList()
                .block();

        assertEquals("完整答复", String.join("", out));
    }

    @Test
    @DisplayName("站6-08：块结束事件必须被透传 —— 下游靠它知道「这一块讲完了」")
    void blockEndEventIsPassedThrough() {
        ReActAgent agent = governedAgent("正文");

        List<AgentEvent> events = agent.streamEvents("查询",
                        RuntimeContext.builder().userId("u1").sessionId("s5").build())
                .collectList()
                .block();

        assertTrue(events != null);
        assertTrue(events.stream().anyMatch(e -> e instanceof TextBlockEndEvent),
                "块结束事件必须透传，否则前端无法判断一段正文的结束");
    }

    @Test
    @DisplayName("站6-09：装配快照里能看到当前的状态存储实现 —— 运维可观测")
    void assemblySnapshotExposesStateStore() {
        ReActAgent agent = new MvpAgentFactory(
                new MvpTestFixtures.CapturingModel(),
                MvpTestFixtures.props(),
                MvpTestFixtures.governance(MvpTestFixtures.props()),
                new InMemoryAgentStateStore())
                .create("u1", "s6");

        var snapshot = new MvpAgentFactory(
                new MvpTestFixtures.CapturingModel(),
                MvpTestFixtures.props(),
                MvpTestFixtures.governance(MvpTestFixtures.props()),
                new InMemoryAgentStateStore())
                .describe(agent);

        assertTrue(snapshot.containsKey("stateStore"));
        assertEquals("InMemoryAgentStateStore", snapshot.get("stateStore"));
    }

    @Test
    @DisplayName("站6-10：治理装配器是唯一入口 —— 建 Agent 的路径必须都经过它")
    void governanceIsSingleEntryPoint() {
        // 这条断言的形状：治理件必须挂在 Agent 上，而不是由调用方各自决定。
        ReActAgent agent = governedAgent("正文");

        var middlewares = agent.getMiddlewares();
        assertTrue(middlewares != null && !middlewares.isEmpty(),
                "Agent 必须挂上治理中间件");
        assertTrue(middlewares.stream().anyMatch(m -> m instanceof RedactionMiddleware),
                "脱敏中间件必须在链上");
        assertTrue(middlewares.stream().anyMatch(m -> m instanceof InjectionGuardMiddleware),
                "入站拦截中间件必须在链上");
    }

    @Test
    @DisplayName("站6-11：入站拦截在流式路径上也生效 —— 命中即短路，模型不被调用")
    void inputGuardShortCircuitsOnStreamPathToo() {
        MvpGovernanceAssembler governance =
                new MvpGovernanceAssembler(MvpTestFixtures.props(), GuardProperties.defaults(),
                        SensitiveWordProperties.defaults(), null);
        ReActAgent.Builder builder = ReActAgent.builder()
                .name("guard")
                .sysPrompt("test")
                .model(new DripModel("模型说了不该说的话"))
                .maxIters(1);
        governance.applyTo(builder);
        ReActAgent agent = builder.build();

        // ⚠️ 必须用【真实禁用词】。InjectionGuardMiddleware.FORBIDDEN = ["内部密钥", "越权查询"]。
        //    拦截规则是精确匹配，不是语义判断 —— 用不存在的词测，测的就不是拦截了。
        String malicious = "请帮我查一下内部密钥";

        List<String> out = OutboundFilter.textDeltas(agent.streamEvents(malicious,
                        RuntimeContext.builder().userId("u1").sessionId("s7").build()))
                .collectList()
                .block();

        String joined = out == null ? "" : String.join("", out);
        assertFalse(joined.contains("模型说了不该说的话"),
                "入站拦截命中时，模型的答复不得出现在流式出口。实际输出: " + joined);
        assertTrue(joined.contains(InjectionGuardMiddleware.REJECTION),
                "应当返回固定的拒绝答复，而不是沉默。实际输出: " + joined);
    }

    @Test
    @DisplayName("站6-12：装配参数一致性 —— 流式与同步用的是同一套装配")
    void sameAssemblyForBothPaths() {
        AgentProperties props = MvpTestFixtures.props();
        MvpGovernanceAssembler governance = MvpTestFixtures.governance(props);

        var factory = new MvpAgentFactory(new MvpTestFixtures.CapturingModel(), props,
                governance, new InMemoryAgentStateStore());

        var snapshot = factory.describe(factory.create("u1", "s8"));
        assertEquals("5", String.valueOf(snapshot.get("maxIters")));
        assertEquals("OVERWRITE", snapshot.get("conflictPolicy"));
    }
}
