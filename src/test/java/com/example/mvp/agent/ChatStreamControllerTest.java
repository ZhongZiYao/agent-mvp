package com.example.mvp.agent;

import com.example.mvp.ChatStreamController;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.Flux;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 站 6：<b>SSE 端点的帧契约测试</b>。
 *
 * <h3>为什么不用 {@code @WebFluxTest} 切片</h3>
 * <p>Spring Boot 4 把切片测试注解拆到了独立模块（{@code spring-boot-webflux-test}），
 * 本项目<b>没有也不打算引入</b> —— 因为本工程有一条硬纪律：
 * <b>测试不联网、不烧 token、零外部依赖</b>。
 * 引入切片测试意味着要拉新的测试模块并启动 Spring 上下文，
 * 收益（测 HTTP 报文格式）远小于代价（门禁变重、CI 变慢、失败点变多）。</p>
 *
 * <p><b>替代方案</b>：直接调用端点方法，断言它返回的 {@code Flux<ServerSentEvent>} 的契约
 * —— 事件名、负载结构、帧顺序、流末收尾。
 * <b>HTTP 层的「有没有正确地变成 SSE 文本」由 Spring 的
 * {@code ServerSentEventHttpMessageWriter} 保证</b>（那是框架的事，不是我们要验证的事）。</p>
 *
 * <p>⚠️ 本测试类放在 {@code com.example.mvp.agent} 包里 ——
 * 因为 {@code MvpTestFixtures} 是<b>包私有</b>的（刻意不公开），
 * 跨包用不了。与其把它提成 public（削弱封装），不如把测试放在能用到它的包里。</p>
 */
class ChatStreamControllerTest {

    private static final String PHONE = "13800138000";
    private static final String MASKED = "138****8000";

    /** 逐字吐 delta 的模型。 */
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

    /** 装好治理链的控制器（与生产装配同构）。 */
    private static ChatStreamController controller(Model model) {
        var props = MvpTestFixtures.props();
        var governance = MvpTestFixtures.governance(props);
        var factory = new MvpAgentFactory(model, props, governance, new InMemoryAgentStateStore());
        return new ChatStreamController(factory);
    }

    @Test
    @DisplayName("站6-13：SSE 帧序列 —— delta 若干 + done 收尾")
    void sseFrameSequence() {
        ChatStreamController controller = controller(new DripModel("您好"));

        List<ServerSentEvent<Object>> frames = controller
                .stream(new ChatStreamController.ChatRequest("s-1", "你好"))
                .collectList()
                .block();

        assertNotNull(frames);
        assertTrue(frames.size() >= 2, "至少要有 delta 帧与 done 帧，实际: " + frames.size());

        assertEquals("delta", frames.get(0).event(), "第一帧必须是 delta");
        assertEquals("done", frames.get(frames.size() - 1).event(), "最后一帧必须是 done");
    }

    @Test
    @DisplayName("站6-14：delta 帧的负载是 {text}")
    void deltaPayloadShape() {
        ChatStreamController controller = controller(new DripModel("你好"));

        List<ServerSentEvent<Object>> frames = controller
                .stream(new ChatStreamController.ChatRequest("s-2", "你好"))
                .collectList()
                .block();

        assertNotNull(frames);
        Object data = frames.get(0).data();
        assertTrue(data instanceof ChatStreamController.DeltaPayload,
                "delta 帧负载必须是 DeltaPayload，实际: " + data.getClass());
        assertNotNull(((ChatStreamController.DeltaPayload) data).text());
    }

    @Test
    @DisplayName("站6-15：done 帧带完整答复与生效的会话号")
    void donePayloadCarriesFullReply() {
        ChatStreamController controller = controller(new DripModel("完整答复内容"));

        List<ServerSentEvent<Object>> frames = controller
                .stream(new ChatStreamController.ChatRequest("s-3", "你好"))
                .collectList()
                .block();

        assertNotNull(frames);
        ServerSentEvent<Object> last = frames.get(frames.size() - 1);
        assertEquals("done", last.event());

        Object data = last.data();
        assertTrue(data instanceof ChatStreamController.DonePayload);
        ChatStreamController.DonePayload done = (ChatStreamController.DonePayload) data;
        assertEquals("s-3", done.sessionId(), "done 帧必须带回生效的会话号");
        assertEquals("完整答复内容", done.reply(), "done 帧必须带完整答复（累积分片的结果）");
    }

    @Test
    @DisplayName("站6-16：⚠️ 流式出口不得出现原始手机号 —— 站 4 的漏洞不能在 SSE 上重演")
    void sseMustNotLeakRawPhone() {
        ChatStreamController controller = controller(new DripModel("手机号 " + PHONE + " 已登记"));

        List<ServerSentEvent<Object>> frames = controller
                .stream(new ChatStreamController.ChatRequest("s-4", "查手机号"))
                .collectList()
                .block();

        assertNotNull(frames);
        StringBuilder all = new StringBuilder();
        for (ServerSentEvent<Object> frame : frames) {
            Object data = frame.data();
            if (data instanceof ChatStreamController.DeltaPayload delta) {
                all.append(delta.text());
            } else if (data instanceof ChatStreamController.DonePayload done) {
                all.append(done.reply());
            }
        }

        assertFalse(all.toString().contains(PHONE),
                "SSE 出口出现原始手机号 —— 站 4 的漏洞重演！实际输出: " + all);
        assertTrue(all.toString().contains(MASKED),
                "应当输出脱敏后的手机号，实际输出: " + all);
    }

    @Test
    @DisplayName("站6-17：会话号缺省时新建一个，且不写死")
    void sessionIdIsGeneratedWhenAbsent() {
        ChatStreamController controller = controller(new DripModel("答复"));

        List<ServerSentEvent<Object>> frames = controller
                .stream(new ChatStreamController.ChatRequest(null, "你好"))
                .collectList()
                .block();

        assertNotNull(frames);
        ChatStreamController.DonePayload done = (ChatStreamController.DonePayload)
                frames.get(frames.size() - 1).data();

        assertNotNull(done.sessionId());
        assertFalse(done.sessionId().isBlank());
        assertTrue(done.sessionId().startsWith("demo-"),
                "生成的会话号应带用户前缀，实际: " + done.sessionId());
    }

    @Test
    @DisplayName("站6-18：两次不同请求拿到不同会话号（不共用一份历史）")
    void differentRequestsGetDifferentSessions() {
        ChatStreamController controller = controller(new DripModel("答复"));

        List<ServerSentEvent<Object>> f1 = controller
                .stream(new ChatStreamController.ChatRequest(null, "a"))
                .collectList().block();
        List<ServerSentEvent<Object>> f2 = controller
                .stream(new ChatStreamController.ChatRequest(null, "b"))
                .collectList().block();

        assertNotNull(f1);
        assertNotNull(f2);
        String s1 = ((ChatStreamController.DonePayload) f1.get(f1.size() - 1).data()).sessionId();
        String s2 = ((ChatStreamController.DonePayload) f2.get(f2.size() - 1).data()).sessionId();

        assertFalse(s1.equals(s2), "两次独立请求必须拿到不同会话号，否则会共用对话历史");
    }

    @Test
    @DisplayName("站6-19：同步与流式两条出口的最终文本一致")
    void syncAndStreamAgree() {
        String answer = "您好，您的订单已发货。";

        // 同步出口
        var props = MvpTestFixtures.props();
        var factory = new MvpAgentFactory(new DripModel(answer), props,
                MvpTestFixtures.governance(props), new InMemoryAgentStateStore());
        Msg syncMsg = factory.create("u1", "s-sync")
                .call("查询", factory.contextFor("u1", "s-sync"))
                .block();

        // 流式出口
        ChatStreamController controller = controller(new DripModel(answer));
        List<ServerSentEvent<Object>> frames = controller
                .stream(new ChatStreamController.ChatRequest("s-sync", "查询"))
                .collectList().block();

        assertNotNull(syncMsg);
        assertNotNull(frames);
        ChatStreamController.DonePayload done = (ChatStreamController.DonePayload)
                frames.get(frames.size() - 1).data();

        assertEquals(syncMsg.getTextContent(), done.reply(),
                "两条出口的最终文本必须一致 —— 不一致说明治理在两条路上行为不同");
    }
}
