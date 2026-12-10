package com.example.mvp.agent.middleware;

import com.example.mvp.config.MemoryProperties;
import com.example.mvp.service.chatlog.ChatCompaction;
import com.example.mvp.service.chatlog.ChatCompactionStore;
import com.example.mvp.service.chatlog.InMemoryChatCompactionStore;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.state.InMemoryAgentStateStore;
import io.agentscope.core.tool.Toolkit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 11 阶段 B6：上下文压缩。
 *
 * <p>四条钉住：① 超阈值才压；② 压缩后有留痕；③ <b>摘要落库前必须脱敏</b>；
 * ④ 压缩失败要能退回（不能拖垮整轮对话）。</p>
 */
class ContextCompactionMiddlewareTest {

    /** 假模型：识别摘要请求，返回可预测的摘要；其余当正常答复。 */
    private static final class FakeModel implements Model {
        private final List<String> calls = new ArrayList<>();
        private final String summary;
        private final boolean failOnSummary;

        /** 摘要这一轮的 finish_reason（★ 站 32：非 stop ⇒ 必须放弃压缩）。 */
        private final String summaryFinishReason;

        FakeModel(String summary, boolean failOnSummary) {
            this(summary, failOnSummary, null);
        }

        FakeModel(String summary, boolean failOnSummary, String summaryFinishReason) {
            this.summary = summary;
            this.failOnSummary = failOnSummary;
            this.summaryFinishReason = summaryFinishReason;
        }

        @Override
        public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools,
                                         GenerateOptions options) {
            String last = messages.isEmpty() ? "" : String.valueOf(messages.get(messages.size() - 1).getTextContent());
            if (last.contains("请压缩")) {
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
            return Flux.just(ChatResponse.builder()
                    .content(List.of(TextBlock.builder().text("好的，这是答复。").build()))
                    .build());
        }

        @Override
        public String getModelName() {
            return "fake";
        }
    }

    private static MemoryProperties props(int trigger, int keep) {
        return new MemoryProperties(true, trigger, keep, 200, 50);
    }

    private static ReActAgent agent(Model model, ContextCompactionMiddleware compaction) {
        return ReActAgent.builder()
                .name("mvp-test")
                .description("压缩测试")
                .sysPrompt("你是客服")
                .model(model)
                .toolkit(new Toolkit())
                .maxIters(2)
                .stateStore(new InMemoryAgentStateStore())
                .defaultSessionId("s1")
                .middleware(compaction)
                .build();
    }

    private static RuntimeContext ctx() {
        return RuntimeContext.builder().userId("u1").sessionId("s1").build();
    }

    @Test
    @DisplayName("★ 超过阈值才压缩，并留下压缩留痕")
    void compactsWhenOverThreshold() {
        FakeModel model = new FakeModel("摘要：用户咨询订单 SO202611250001 的进度。", false);
        ChatCompactionStore store = new InMemoryChatCompactionStore();
        ContextCompactionMiddleware compaction =
                new ContextCompactionMiddleware(model, store, props(100, 2));
        ReActAgent agent = agent(model, compaction);

        // 第一轮：长消息，但【还没有可压的材料】（只有 system + 这一条）⇒ 不压缩
        agent.call("我的订单 SO202611250001 到哪了？" + "x".repeat(300), ctx()).block();
        assertEquals(0, store.countBySession("s1"), "没有可压材料时不应压缩");

        // 第二轮：此时历史里的第一条长消息成了可压材料 ⇒ 压缩
        agent.call("再问一句", ctx()).block();

        List<ChatCompaction> records = store.listBySession("s1", "u1", 10);
        assertEquals(1, records.size(), "应留下 1 条压缩留痕");
        ChatCompaction record = records.get(0);
        assertEquals("u1", record.userId());
        assertEquals(1, record.generation());
        assertTrue(record.summary().contains("SO202611250001"), "摘要应保留关键事实，实际: " + record.summary());
        assertTrue(record.contextCharsAfter() < record.contextCharsBefore(),
                "压缩后字符数必须变小：" + record.contextCharsBefore() + " → " + record.contextCharsAfter());
        assertTrue(model.calls.contains("summary"), "应调用过一次摘要模型");
    }

    @Test
    @DisplayName("★ 摘要落库前必须脱敏（压缩的是历史消息，里面可能有手机号）")
    void summaryIsRedactedBeforePersisting() {
        FakeModel model = new FakeModel("用户说手机号 13800138000 催单。", false);
        ChatCompactionStore store = new InMemoryChatCompactionStore();
        ContextCompactionMiddleware compaction =
                new ContextCompactionMiddleware(model, store, props(100, 2));
        ReActAgent agent = agent(model, compaction);

        agent.call("我的手机号是 13800138000" + "y".repeat(300), ctx()).block();
        agent.call("催一下我的订单", ctx()).block();

        ChatCompaction record = store.listBySession("s1", "u1", 1).get(0);
        assertFalse(record.summary().contains("13800138000"),
                "落库的摘要里不得出现完整手机号，实际: " + record.summary());
        assertTrue(record.summary().contains("138"), "应是掩码后的号码，实际: " + record.summary());
    }

    @Test
    @DisplayName("★ 站32：摘要被长度截断 ⇒ 放弃压缩（半截摘要不能当完整摘要用）")
    void truncatedSummaryIsRejected() {
        // 摘要这一轮撞了输出上限（finish_reason=length）⇒ 拿到的只是半截摘要
        FakeModel model = new FakeModel("摘要：用户咨询订单 SO202611250001 的", false, "length");
        ChatCompactionStore store = new InMemoryChatCompactionStore();
        ContextCompactionMiddleware compaction =
                new ContextCompactionMiddleware(model, store, props(100, 2));
        ReActAgent agent = agent(model, compaction);

        agent.call("我的订单 SO202611250001 到哪了？" + "x".repeat(300), ctx()).block();
        agent.call("再问一句", ctx()).block();

        assertEquals(0, store.countBySession("s1"),
                "摘要被截断时不得留下压缩留痕（半截摘要等于把历史换成残缺版）");
    }

    @Test
    @DisplayName("★ 压缩失败退回按条截断，不让整轮对话失败")
    void failureFallsBackToTruncation() {
        FakeModel model = new FakeModel("不会用到", true);
        ChatCompactionStore store = new InMemoryChatCompactionStore();
        ContextCompactionMiddleware compaction =
                new ContextCompactionMiddleware(model, store, props(100, 2));
        ReActAgent agent = agent(model, compaction);

        agent.call("你好", ctx()).block();
        // 摘要失败 ⇒ 走回退裁剪；这一轮【不能】抛异常
        String reply = agent.call("长问题" + "z".repeat(500), ctx()).block().getTextContent();

        assertTrue(reply.contains("答复"), "应仍然给出答复，实际: " + reply);
        // 回退裁剪不写留痕（没有摘要 ⇒ 没有可留的东西）
        assertEquals(0, store.countBySession("s1"), "回退路径不产生摘要留痕");
    }

    @Test
    @DisplayName("★ 摘要不比原文短 ⇒ 放弃压缩（不能把上下文越压越大）")
    void refusesToGrowTheContext() {
        FakeModel model = new FakeModel("摘要：用户咨询订单进度。", false);
        ChatCompactionStore store = new InMemoryChatCompactionStore();
        ContextCompactionMiddleware compaction =
                new ContextCompactionMiddleware(model, store, props(100, 2));
        ReActAgent agent = agent(model, compaction);

        // 第一轮：短消息（可压材料比摘要还短）
        agent.call("你好", ctx()).block();
        agent.call("再问一句", ctx()).block();

        assertEquals(0, store.countBySession("s1"), "摘要不比原文短时不该留下压缩记录");
        assertFalse(model.calls.contains("summary"), "这种情况根本不该调摘要模型");
    }

    @Test
    @DisplayName("★ 默认关闭时中间件根本不存在（不调模型、不花钱）")
    void disabledByDefault() {
        assertFalse(new MemoryProperties(null, null, null, null, null).resolvedCompactionEnabled());
    }
}
