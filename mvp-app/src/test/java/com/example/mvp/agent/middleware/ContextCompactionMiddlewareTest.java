package com.example.mvp.agent.middleware;

import com.example.mvp.agent.context.AgentContextChars;
import com.example.mvp.agent.context.AgentContextTrimmer;
import com.example.mvp.agent.config.MemoryProperties;
import com.example.mvp.identity.session.ChatCompaction;
import com.example.mvp.identity.session.ChatCompactionStore;
import com.example.mvp.identity.session.InMemoryChatCompactionStore;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.state.InMemoryAgentStateStore;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import io.agentscope.core.tool.Toolkit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 32 阶段一：<b>整轮上下文总预算</b>（两道门：裁剪 + 压缩）。
 *
 * <p>本类钉住七件事：</p>
 * <ol>
 *   <li><b>压缩后系统提示词不丢</b> —— 站 32 挖出来的洞：压缩重建上行列表时
 *       把框架拼在最前面的 {@code SYSTEM} 一起丢了；</li>
 *   <li><b>压缩优先于裁剪</b>（贵的先做 ⇒ 不行再退回便宜的），对齐参考实现；</li>
 *   <li><b>压缩失败退回裁剪</b>，不拖垮整轮；</li>
 *   <li><b>摘要被截断 ⇒ 放弃压缩</b>；</li>
 *   <li><b>摘要不比原文短 ⇒ 放弃压缩</b>；</li>
 *   <li><b>摘要落库前脱敏</b>；</li>
 *   <li><b>素材计量按 AgentContextChars 口径</b>（含工具结果正文）。</li>
 * </ol>
 */
class ContextCompactionMiddlewareTest {

    /** 摘要请求的识别标志（prompt 里有这三个字）。 */
    private static final String SUMMARY_MARK = "请压缩";

    /**
     * 可编排的假模型。
     *
     * <p>三种行为：<b>摘要</b>（prompt 含「请压缩」）、<b>工具调用</b>（可选）、
     * <b>普通答复</b>。每次调用的入参原样截获 —— 「模型到底看到了什么」是本类的核心断言对象。</p>
     */
    private static final class ScriptedModel implements Model {
        private final List<String> calls = new ArrayList<>();
        private final List<List<Msg>> captured = new ArrayList<>();
        private final String summary;
        private final boolean failOnSummary;
        private final String summaryFinishReason;
        private final boolean withTool;

        ScriptedModel(String summary, boolean failOnSummary, String summaryFinishReason, boolean withTool) {
            this.summary = summary;
            this.failOnSummary = failOnSummary;
            this.summaryFinishReason = summaryFinishReason;
            this.withTool = withTool;
        }

        @Override
        public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools,
                                         GenerateOptions options) {
            captured.add(List.copyOf(messages));
            String last = messages.isEmpty() ? "" : String.valueOf(messages.get(messages.size() - 1).getTextContent());
            if (last.contains(SUMMARY_MARK)) {
                calls.add("summary");
                if (failOnSummary) {
                    return Flux.error(new IllegalStateException("摘要模型不可用"));
                }
                ChatResponse.Builder builder = ChatResponse.builder()
                        .content(List.of(TextBlock.builder().text(summary).build()));
                if (summaryFinishReason != null) {
                    builder.finishReason(summaryFinishReason);
                }
                return Flux.just(builder.build());
            }
            calls.add("answer");
            if (withTool) {
                Msg tail = messages.get(messages.size() - 1);
                if (tail.getRole() != MsgRole.TOOL) {
                    return Flux.just(ChatResponse.builder()
                            .content(List.of(ToolUseBlock.builder()
                                    .id("call_" + calls.size())
                                    .name("search_policy")
                                    .input(Map.of("query", "退款多久到账"))
                                    .build()))
                            .build());
                }
            }
            return Flux.just(ChatResponse.builder()
                    .content(List.of(TextBlock.builder().text("好的，这是答复。").build()))
                    .build());
        }

        @Override
        public String getModelName() {
            return "scripted";
        }

        /** 最后一次模型调用看到的消息。 */
        List<Msg> lastSeen() {
            return captured.get(captured.size() - 1);
        }
    }

    /** 探针工具：返回一条够长的检索结果（顶得过裁剪门）。 */
    public static final class ProbeTools {

        @Tool(name = "search_policy", description = "检索平台售后政策原文")
        public String searchPolicy(
                @ToolParam(name = "query", description = "问题", required = false) String query,
                @ToolParam(name = "category", description = "分类", required = false) String category) {
            return "检索到 1 条平台政策：退款申请通过后 1-3 个工作日到账。" + "政策正文。".repeat(150);
        }
    }

    /**
     * 预算参数。
     *
     * @param window   一轮上下文总预算（字符）
     * @param keep     遗留项：切点之后至少保留多少条消息
     */
    private static MemoryProperties props(boolean compactionEnabled, int window, int keep) {
        return new MemoryProperties(compactionEnabled, null, keep, null, null, window,
                null, null, null, null, null, null);
    }

    private static ReActAgent agent(Model model, ContextCompactionMiddleware compaction, boolean withTool) {
        Toolkit toolkit = new Toolkit();
        if (withTool) {
            toolkit.registerTool(new ProbeTools());
        }
        return ReActAgent.builder()
                .name("mvp-test")
                .description("上下文预算测试")
                .sysPrompt("你是客服")
                .model(model)
                .toolkit(toolkit)
                .maxIters(3)
                .stateStore(new InMemoryAgentStateStore())
                .defaultSessionId("s1")
                .middleware(compaction)
                .build();
    }

    private static RuntimeContext ctx() {
        return RuntimeContext.builder().userId("u1").sessionId("s1").build();
    }

    // ── 用例 ───────────────────────────────────────────────────

    @Test
    @DisplayName("★ 压缩后【系统提示词不能丢】—— 上行列表必须仍以 SYSTEM 开头")
    void keepsSystemPromptAfterCompaction() {
        ScriptedModel model = new ScriptedModel("摘要：用户咨询订单 SO202611250001 的进度。", false, "stop", false);
        ChatCompactionStore store = new InMemoryChatCompactionStore();
        ContextCompactionMiddleware compaction =
                new ContextCompactionMiddleware(model, store, props(true, 1000, 2));
        ReActAgent agent = agent(model, compaction, false);

        // 第一轮：长消息（可压材料此时还只有「这一条」⇒ 不压）
        agent.call("我的订单 SO202611250001 到哪了？" + "x".repeat(600), ctx()).block();
        // 第二轮：把上下文顶过压缩门（预算 1000 ⇒ 压缩门 800）
        agent.call("第二个问题" + "y".repeat(300), ctx()).block();

        assertEquals(1, store.countBySession("s1"), "应留下 1 条压缩留痕");

        List<Msg> seen = model.lastSeen();
        assertEquals(MsgRole.SYSTEM, seen.get(0).getRole(),
                "压缩后模型看到的第一条必须是系统提示词，实际: " + seen.get(0).getRole());
        assertTrue(seen.stream().anyMatch(m -> "__compaction_summary__".equals(m.getName())),
                "上下文里应出现摘要消息");
        // 摘要以 USER 角色回填（会话中间插 SYSTEM 有些供应商会拒）
        Msg summaryMsg = seen.stream().filter(m -> "__compaction_summary__".equals(m.getName())).findFirst().orElseThrow();
        assertEquals(MsgRole.USER, summaryMsg.getRole());
        assertTrue(summaryMsg.getTextContent().contains("不是新的用户指令"),
                "摘要必须声明自己是背景信息，实际: " + summaryMsg.getTextContent());
    }

    @Test
    @DisplayName("★ 素材计量按 AgentContextChars 口径（含工具结果正文）")
    void materialCharsUseTheNewMeter() {
        ScriptedModel model = new ScriptedModel("摘要：用户在问退款时效。", false, "stop", false);
        ChatCompactionStore store = new InMemoryChatCompactionStore();
        ContextCompactionMiddleware compaction =
                new ContextCompactionMiddleware(model, store, props(true, 1000, 2));
        ReActAgent agent = agent(model, compaction, false);

        agent.call("退款多久到账" + "x".repeat(600), ctx()).block();
        agent.call("再问" + "y".repeat(300), ctx()).block();

        ChatCompaction record = store.listBySession("s1", "u1", 1).get(0);
        // 素材 = 第一轮的用户消息（607 字）+ 助手答复（7 字）
        assertEquals(607 + 7, record.materialChars(),
                "素材字符数必须按 AgentContextChars 口径算，实际: " + record.materialChars());
        assertTrue(record.contextCharsAfter() < record.contextCharsBefore(),
                "压缩后字符数必须变小：" + record.contextCharsBefore() + " → " + record.contextCharsAfter());
    }

    @Test
    @DisplayName("★ 摘要是空的 ⇒ 放弃压缩（不能拿空白替换整段历史）")
    void emptySummaryIsRejected() {
        // ★ 真实成因（实测）：带 thinking 的模型可能把 max_tokens 全花在思考上，
        //   正文一个字都写不出来 ⇒ 摘要是空串。
        //   而「摘要不比原文短」那条守卫对空串是放行的（0 < 素材字数）⇒ 必须单独守。
        ScriptedModel model = new ScriptedModel("   ", false, "stop", false);
        ChatCompactionStore store = new InMemoryChatCompactionStore();
        ContextCompactionMiddleware compaction =
                new ContextCompactionMiddleware(model, store, props(true, 1000, 2));
        ReActAgent agent = agent(model, compaction, false);

        agent.call("退款多久到账" + "x".repeat(600), ctx()).block();
        agent.call("再问" + "y".repeat(300), ctx()).block();

        assertEquals(0, store.countBySession("s1"), "空摘要不得留下压缩留痕");
        assertFalse(model.lastSeen().stream().anyMatch(m -> "__compaction_summary__".equals(m.getName())),
                "空摘要时上下文里不该出现摘要消息（否则历史被换成空白）");
    }

    @Test
    @DisplayName("★ 摘要落库前必须脱敏（压缩的是历史消息，里面可能有手机号）")
    void summaryIsRedactedBeforePersisting() {
        ScriptedModel model = new ScriptedModel("用户说手机号 13800138000 催单。", false, "stop", false);
        ChatCompactionStore store = new InMemoryChatCompactionStore();
        ContextCompactionMiddleware compaction =
                new ContextCompactionMiddleware(model, store, props(true, 1000, 2));
        ReActAgent agent = agent(model, compaction, false);

        agent.call("我的手机号是 13800138000" + "y".repeat(600), ctx()).block();
        agent.call("催一下我的订单" + "z".repeat(300), ctx()).block();

        ChatCompaction record = store.listBySession("s1", "u1", 1).get(0);
        assertFalse(record.summary().contains("13800138000"),
                "落库的摘要里不得出现完整手机号，实际: " + record.summary());
        assertTrue(record.summary().contains("138"), "应是掩码后的号码，实际: " + record.summary());
    }

    @Test
    @DisplayName("★ 摘要被长度截断 ⇒ 放弃压缩（半截摘要不能当完整摘要用）")
    void truncatedSummaryIsRejected() {
        ScriptedModel model = new ScriptedModel("摘要：用户咨询订单 SO202611250001 的", false, "length", false);
        ChatCompactionStore store = new InMemoryChatCompactionStore();
        ContextCompactionMiddleware compaction =
                new ContextCompactionMiddleware(model, store, props(true, 1000, 2));
        ReActAgent agent = agent(model, compaction, false);

        agent.call("我的订单 SO202611250001 到哪了？" + "x".repeat(600), ctx()).block();
        agent.call("第二个问题" + "y".repeat(300), ctx()).block();

        assertEquals(0, store.countBySession("s1"),
                "摘要被截断时不得留下压缩留痕（半截摘要等于把历史换成残缺版）");
    }

    @Test
    @DisplayName("★ 摘要不比原文短 ⇒ 放弃压缩（不能把上下文越压越大）")
    void refusesToGrowTheContext() {
        String longSummary = "摘".repeat(700);
        ScriptedModel model = new ScriptedModel(longSummary, false, "stop", false);
        ChatCompactionStore store = new InMemoryChatCompactionStore();
        ContextCompactionMiddleware compaction =
                new ContextCompactionMiddleware(model, store, props(true, 1000, 2));
        ReActAgent agent = agent(model, compaction, false);

        agent.call("你好" + "x".repeat(600), ctx()).block();
        agent.call("再问一句" + "y".repeat(300), ctx()).block();

        assertEquals(0, store.countBySession("s1"), "摘要不比原文短时不该留下压缩记录");
        // ★ 摘要是在模型返回之后才比长度的（返回前无从得知）⇒ 关键断言是
        //   【上下文没有被摘要替换掉】，而不是「模型没被调用」。
        assertFalse(model.lastSeen().stream().anyMatch(m -> "__compaction_summary__".equals(m.getName())),
                "摘要不比原文短时，上下文里不该出现摘要消息");
    }

    @Test
    @DisplayName("★ 找不到安全切点 ⇒ 根本不调摘要模型")
    void refusesToCompactWithoutASafeCutoff() {
        ScriptedModel model = new ScriptedModel("摘要：用户在问退款时效。", false, "stop", false);
        ChatCompactionStore store = new InMemoryChatCompactionStore();
        ContextCompactionMiddleware compaction =
                new ContextCompactionMiddleware(model, store, props(true, 1000, 2));
        ReActAgent agent = agent(model, compaction, false);

        // 只有一条消息时，往前找不到任何「用户轮起点」可切 ⇒ 不该调模型
        agent.call("短问题", ctx()).block();

        assertFalse(model.calls.contains("summary"), "没有可压的材料就不该调摘要模型");
        assertEquals(0, store.countBySession("s1"));
    }

    @Test
    @DisplayName("★ 压缩失败退回【工具结果裁剪】，不拖垮整轮对话")
    void failureFallsBackToTrimming() {
        ScriptedModel model = new ScriptedModel("不会用到", true, null, true);
        ChatCompactionStore store = new InMemoryChatCompactionStore();
        ContextCompactionMiddleware compaction =
                new ContextCompactionMiddleware(model, store, props(true, 1000, 2));
        ReActAgent agent = agent(model, compaction, true);

        for (int i = 0; i < 4; i++) {
            agent.call("问题" + i + "x".repeat(200), ctx()).block();
        }

        assertEquals(0, store.countBySession("s1"), "摘要失败不应留下压缩留痕");
        assertTrue(hasEvictedPlaceholder(model.lastSeen()),
                "压缩失败应退回工具结果裁剪，实际模型看到的是: " + model.lastSeen());
    }

    @Test
    @DisplayName("★ 压缩默认关闭，但【裁剪默认开启】且不调模型")
    void compactionOffButTrimOnByDefault() {
        ScriptedModel model = new ScriptedModel("不会用到", false, null, true);
        ChatCompactionStore store = new InMemoryChatCompactionStore();
        ContextCompactionMiddleware compaction =
                new ContextCompactionMiddleware(model, store, props(false, 1000, 2));
        ReActAgent agent = agent(model, compaction, true);

        for (int i = 0; i < 4; i++) {
            agent.call("问题" + i + "x".repeat(200), ctx()).block();
        }

        assertFalse(model.calls.contains("summary"), "压缩关着就不该调摘要模型");
        assertEquals(0, store.countBySession("s1"));
        assertTrue(hasEvictedPlaceholder(model.lastSeen()),
                "裁剪默认开启 ⇒ 老工具结果应被换成占位");
    }

    @Test
    @DisplayName("★ 未过裁剪门 ⇒ 不动上下文")
    void leavesContextAloneBelowTheGate() {
        ScriptedModel model = new ScriptedModel("不会用到", false, null, true);
        ChatCompactionStore store = new InMemoryChatCompactionStore();
        ContextCompactionMiddleware compaction =
                new ContextCompactionMiddleware(model, store, props(false, 100_000, 2));
        ReActAgent agent = agent(model, compaction, true);

        for (int i = 0; i < 4; i++) {
            agent.call("问题" + i, ctx()).block();
        }

        assertFalse(hasEvictedPlaceholder(model.lastSeen()), "没到裁剪门就不该裁");
    }

    @Test
    @DisplayName("★ 裁剪只换工具结果正文，tool_use 与配对 id 都还在")
    void trimmingKeepsToolCallPairing() {
        ScriptedModel model = new ScriptedModel("不会用到", false, null, true);
        ChatCompactionStore store = new InMemoryChatCompactionStore();
        ContextCompactionMiddleware compaction =
                new ContextCompactionMiddleware(model, store, props(false, 1000, 2));
        ReActAgent agent = agent(model, compaction, true);

        for (int i = 0; i < 4; i++) {
            agent.call("问题" + i + "x".repeat(200), ctx()).block();
        }

        List<Msg> seen = model.lastSeen();
        boolean hasToolUse = seen.stream().anyMatch(m -> !m.getContentBlocks(ToolUseBlock.class).isEmpty());
        boolean hasToolResult = seen.stream().anyMatch(m -> !m.getContentBlocks(ToolResultBlock.class).isEmpty());
        assertTrue(hasToolUse, "工具调用必须在");
        assertTrue(hasToolResult, "工具结果必须在（只是正文被换成占位）");
        for (Msg m : seen) {
            for (ToolResultBlock r : m.getContentBlocks(ToolResultBlock.class)) {
                assertTrue(r.getId() != null && !r.getId().isBlank(), "工具结果的配对 id 不能丢");
            }
        }
    }

    @Test
    @DisplayName("★ 预算门由【一个数】派生：改预算就同时改两道门")
    void gatesAreDerivedFromOneNumber() {
        MemoryProperties p = props(true, 8000, 2);
        assertEquals(8000, p.resolvedContextWindowChars());
        assertEquals(4000, p.resolvedTrimTriggerChars(), "裁剪门 = 0.5 × 预算");
        assertEquals(6400, p.resolvedCompactionTriggerChars(), "压缩门 = 0.8 × 预算");
        assertEquals(1600, p.resolvedKeepRecentChars(), "保留段 = 0.2 × 预算");
        assertEquals(800, p.resolvedCompactionSummaryMaxChars(), "摘要目标 = 0.1 × 预算");
    }

    @Test
    @DisplayName("★ 摘要目标有上下限（太短会丢事实，太长压不动）")
    void summaryTargetIsClamped() {
        // 预算 2000 ⇒ 0.1 × 2000 = 200，低于下限 400 ⇒ 抬到 400
        assertEquals(400, props(true, 2000, 2).resolvedCompactionSummaryMaxChars());
        // 预算 60000 ⇒ 0.1 × 60000 = 6000，高于上限 2000 ⇒ 压到 2000
        assertEquals(2000, props(true, 60_000, 2).resolvedCompactionSummaryMaxChars());
    }

    /** 模型看到的消息里有没有「已被裁剪」的工具结果占位。 */
    private static boolean hasEvictedPlaceholder(List<Msg> messages) {
        for (Msg m : messages) {
            for (ToolResultBlock r : m.getContentBlocks(ToolResultBlock.class)) {
                for (ContentBlock b : r.getOutput()) {
                    if (b instanceof TextBlock text && text.getText() != null
                            && text.getText().startsWith(AgentContextTrimmer.EVICTED_PREFIX)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    @Test
    @DisplayName("★ 计量口径：压缩前后都用 AgentContextChars（工具结果算进去）")
    void meterSeesToolPayload() {
        ScriptedModel model = new ScriptedModel("摘要：用户在问退款时效。", false, "stop", true);
        ChatCompactionStore store = new InMemoryChatCompactionStore();
        ContextCompactionMiddleware compaction =
                new ContextCompactionMiddleware(model, store, props(true, 1000, 2));
        ReActAgent agent = agent(model, compaction, true);

        for (int i = 0; i < 4; i++) {
            agent.call("问题" + i + "x".repeat(200), ctx()).block();
        }

        List<Msg> seen = model.lastSeen();
        int byNewMeter = AgentContextChars.total(seen);
        int byOldMeter = 0;
        for (Msg m : seen) {
            if (m.getTextContent() != null) {
                byOldMeter += m.getTextContent().length();
            }
        }
        assertTrue(byNewMeter > byOldMeter,
                "新口径必须比旧口径大（工具结果正文旧口径看不见）：" + byNewMeter + " vs " + byOldMeter);
    }
}
