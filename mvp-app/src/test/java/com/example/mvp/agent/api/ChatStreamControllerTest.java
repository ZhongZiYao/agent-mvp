package com.example.mvp.agent.api;

import com.example.mvp.agent.MvpAgentFactory;
import com.example.mvp.agent.MvpTestFixtures;
import com.example.mvp.agent.state.InMemoryAgentStateStore;
import com.example.mvp.agent.stream.OutboundFilter;
import com.example.mvp.identity.audit.LoggingAuditSink;

import com.example.mvp.agent.api.ChatStreamController;
import com.example.mvp.agent.api.SseFrame;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.publisher.Flux;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 站 6 + 站 7：<b>SSE 出口的契约测试</b>（Spring MVC 版）。
 *
 * <h3>★ 站 7 换栈后，这套测试为什么必须重写</h3>
 * <p>WebFlux 版：端点返回 {@code Flux<ServerSentEvent>}，
 * 测试 {@code collectList().block()} 就拿到了全部帧 —— <b>帧是可观测的</b>。</p>
 * <p>MVC 版：端点返回 {@link SseEmitter}，<b>帧是「推出去就没了」</b> ——
 * 测试没法回头断言它发了什么。</p>
 *
 * <h3>本测试类的策略：测【纯逻辑】，不测【管道】</h3>
 * <p>把「帧是什么」从「怎么发」里拆出来：</p>
 * <ul>
 *   <li>{@link SseFrame} —— 帧的值对象（事件名 + 负载），<b>直接断言</b>；</li>
 *   <li>{@link OutboundFilter} —— 治理规则所在，<b>是两条出口共用的那一个</b>，直接断言；</li>
 *   <li>端点方法本身 —— 只断言「返回类型是 {@code SseEmitter}」，
 *       <b>不断言它内部发了什么帧</b>。</li>
 * </ul>
 *
 * <p><b>为什么不断言管道</b>：要断言 MVC 管道里发了什么帧，就得
 * ① 反射 {@code ResponseBodyEmitter} 的私有字段（耦合实现细节，Spring 换版本就碎），
 * 或 ② 引 MockMvc 的异步支持（{@code asyncDispatch} 写起来比被测逻辑还长）。
 * <b>两条路都比被测的东西更脆。</b>
 * 真正需要保证「流式不漏脱敏」的那条断言，落在
 * {@code OutboundFilter}（治理规则的唯一所在）上 —— <b>那才是有意义的地方</b>。
 * 「用户真的看到脱敏后的内容」由真机浏览器验证兜底。</p>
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

    /** 装好治理链的工厂（与生产装配同构）。 */
    private static MvpAgentFactory factory(Model model) {
        var props = MvpTestFixtures.props();
        return new MvpAgentFactory(model, props, MvpTestFixtures.governance(props),
                new InMemoryAgentStateStore());
    }

    // ─────────────────────── SseFrame（帧的值对象）───────────────────────

    @Test
    @DisplayName("站7-01：SseFrame 的三种事件名与工厂方法")
    void sseFrameFactories() {
        SseFrame delta = SseFrame.delta("你好");
        assertEquals("delta", delta.eventName());
        assertTrue(delta.isDelta());
        assertEquals("你好", delta.deltaText());

        SseFrame done = SseFrame.done("s-1", "完整答复");
        assertEquals("done", done.eventName());
        assertTrue(done.isDone());
        assertEquals("完整答复", done.doneReply());

        SseFrame error = SseFrame.error("出错了");
        assertEquals("error", error.eventName());
        assertTrue(error.isError());
    }

    @Test
    @DisplayName("站7-02：非 delta 帧取 deltaText 返回 null（不抛异常）")
    void nonDeltaFrameReturnsNull() {
        assertNull(SseFrame.done("s-1", "x").deltaText());
        assertNull(SseFrame.error("x").doneReply());
    }

    @Test
    @DisplayName("站7-03：SseFrame 拒绝 null 的事件名与负载")
    void sseFrameRejectsNulls() {
        assertThrows(NullPointerException.class, () -> new SseFrame(null, "x"));
        assertThrows(NullPointerException.class, () -> new SseFrame("delta", null));
    }

    @Test
    @DisplayName("站41-02：★ delta 帧带上会话号 —— 刷新后能回到【同一轮】")
    void deltaFrameCarriesSessionId() {
        // ★ 站 41 的第二个缺口：会话号原先只在 done 帧回传
        //   ⇒ 用户在回复生成中刷新页面，前端永远拿不到它
        //   ⇒ 刷新回来恢复的是「上一个成功会话」，刚才那一轮根本找不到。
        SseFrame withId = SseFrame.delta("正文", "u-alice-sess1");
        assertTrue(withId.payload() instanceof SseFrame.DeltaPayload);
        SseFrame.DeltaPayload d = (SseFrame.DeltaPayload) withId.payload();
        assertEquals("正文", d.text());
        assertEquals("u-alice-sess1", d.sessionId());

        // 旧的一参工厂仍可用（没有会话号）
        SseFrame legacy = SseFrame.delta("正文");
        assertTrue(legacy.payload() instanceof SseFrame.DeltaPayload);
        SseFrame.DeltaPayload d2 = (SseFrame.DeltaPayload) legacy.payload();
        assertNull(d2.sessionId());
    }

    // ─────────────────────── 端点契约 ───────────────────────

    @Test
    @DisplayName("站7-04：SSE 端点返回 SseEmitter（不是 Flux）—— MVC 的形态")
    void endpointReturnsSseEmitter() {
        ChatStreamController controller = new ChatStreamController(
                factory(new DripModel("您好")), chatSessionService(), new LoggingAuditSink(),
                new com.example.mvp.identity.session.ChatTurnRegistry());

        Object result = controller.stream(
                new ChatStreamController.ChatRequest("s-1", "你好"),
                mockRequest("demo"),
                mockResponse());

        assertTrue(result instanceof SseEmitter,
                "MVC 版的 SSE 端点必须返回 SseEmitter，实际: " + result.getClass());
    }

    /**
     * 站 9：装一个会话服务（内存实现 + 真门）。
     *
     * <p><b>为什么测试里也要真门</b>：端点现在会先过
     * 「用户并发门 + 会话串行锁」，如果测试里给个 mock，
     * 就测不到「租约没释放导致槽位泄漏」这类问题。</p>
     */
    private static com.example.mvp.identity.session.ChatSessionService chatSessionService() {
        return new com.example.mvp.identity.session.ChatSessionService(
                new com.example.mvp.identity.session.InMemoryChatMessageStore(),
                new com.example.mvp.identity.session.InMemoryChatSessionStore(),
                new com.example.mvp.core.concurrency.SessionLock(5),
                new com.example.mvp.core.concurrency.UserConcurrencyGate(5),
                new com.example.mvp.agent.config.ChatConfig.ChatProperties("memory", 5, 5, 20, "truncate", 30));
    }

    /** 模拟一个已通过鉴权的请求（拦截器会把 userId 挂在属性上）。 */
    private static jakarta.servlet.http.HttpServletRequest mockRequest(String userId) {
        org.springframework.mock.web.MockHttpServletRequest request =
                new org.springframework.mock.web.MockHttpServletRequest();
        request.setAttribute(
                com.example.mvp.identity.security.AuthInterceptor.ATTR_USER_ID, userId);
        request.setAttribute(
                com.example.mvp.identity.security.AuthInterceptor.ATTR_USERNAME, userId);
        return request;
    }

    /**
     * ★ 站 16：SSE 端点现在多收一个 {@code HttpServletResponse} ——
     * 用来在每帧之后 {@code flushBuffer()}（否则数据卡在容器的响应缓冲里，
     * 打字机效果消失）。
     */
    private static jakarta.servlet.http.HttpServletResponse mockResponse() {
        return new org.springframework.mock.web.MockHttpServletResponse();
    }

    @Test
    @DisplayName("站7-05：★ 流式出口不得出现原始手机号 —— 站 4 的漏洞不能在 SSE 上重演")
    void sseMustNotLeakRawPhone() {
        MvpAgentFactory factory = factory(new DripModel("手机号 " + PHONE + " 已登记"));

        List<String> visible = OutboundFilter.textDeltas(
                        factory.create("demo", "s-2")
                                .streamEvents("查手机号",
                                        factory.contextFor("demo", "s-2")))
                .collectList()
                .block();

        assertNotNull(visible);
        String joined = String.join("", visible);
        assertFalse(joined.contains(PHONE),
                "SSE 出口出现原始手机号 —— 站 4 的漏洞重演！实际输出: " + joined);
        assertTrue(joined.contains(MASKED),
                "应当输出脱敏后的手机号，实际输出: " + joined);
    }

    @Test
    @DisplayName("站7-06：同步与流式两条出口的最终文本一致")
    void syncAndStreamAgree() {
        String answer = "您好，您的订单已发货。";
        MvpAgentFactory factory = factory(new DripModel(answer));

        Msg syncMsg = factory.create("u1", "s-sync")
                .call("查询", factory.contextFor("u1", "s-sync"))
                .block();

        List<String> visible = OutboundFilter.textDeltas(
                        factory.create("demo", "s-sync")
                                .streamEvents("查询", factory.contextFor("demo", "s-sync")))
                .collectList()
                .block();

        assertNotNull(syncMsg);
        assertNotNull(visible);
        assertEquals(syncMsg.getTextContent(), String.join("", visible),
                "两条出口的最终文本必须一致 —— 不一致说明治理在两条路上行为不同");
    }

    @Test
    @DisplayName("站7-07：会话号缺省时新建一个，不写死常量")
    void sessionIdIsGeneratedWhenAbsent() {
        MvpAgentFactory factory = factory(new DripModel("答复"));
        ChatStreamController controller = new ChatStreamController(factory, chatSessionService(),
                new LoggingAuditSink(), new com.example.mvp.identity.session.ChatTurnRegistry());

        // 端点方法本身不抛异常，且返回的 emitter 非空 —— 证明「缺省会话号」这条路是通的。
        SseEmitter emitter = controller.stream(
                new ChatStreamController.ChatRequest(null, "你好"), mockRequest("demo"), mockResponse());
        assertNotNull(emitter);
    }

    @Test
    @DisplayName("站7-08：请求体字段名与同步出口一致 —— 前端可复用同一个类型")
    void requestShapeIsSharedWithSyncEndpoint() {
        // 两条出口的请求体字段名一致（sessionId / message）——
        // 前端才能用同一个 TS interface。
        var streamReq = new ChatStreamController.ChatRequest("s", "m");
        assertEquals("s", streamReq.sessionId());
        assertEquals("m", streamReq.message());
    }
    @Test
    @DisplayName("站17-01：流式错误对用户只给一句话 —— 技术细节（HTTP 状态码 / JSON / 异常类名）必须收敛")
    void technicalErrorIsSanitizedForUsers() {
        // 实测撞到的真实报文：模型 API 401 时前端整段显示了这段
        RuntimeException raw = new RuntimeException(
                "HTTP transport error during streaming: HTTP request failed with status 401 | "
                        + "{\"type\":\"error\",\"message\":\"invalid api key (2049)\"}");
        String message = ChatStreamController.userFacingMessage(raw);
        assertFalse(message.contains("401"), "不得把 HTTP 状态码甩给用户，实际: " + message);
        assertFalse(message.contains("invalid api key"), "不得把上游细节甩给用户，实际: " + message);
        assertTrue(message.contains("稍后重试"), "应给一句可执行的话，实际: " + message);

        // 业务异常原样保留（对用户是有意义的）
        RuntimeException business = new RuntimeException("并发已达上限，请稍后再试");
        assertEquals("并发已达上限，请稍后再试", ChatStreamController.userFacingMessage(business));

        // 没有消息时也要有一句
        assertTrue(ChatStreamController.userFacingMessage(new RuntimeException()).contains("稍后重试"));
        assertTrue(ChatStreamController.userFacingMessage(null).contains("稍后重试"));

        // ★ 站 14：框架的重试耗尽异常 —— getMessage() 只有「Retries exhausted: 4/4」，
        //   消息里没有 HTTP/JSON/异常类名，但用户一样看不懂 ⇒ 也要收敛。
        RuntimeException retries = new RuntimeException("Retries exhausted: 4/4");
        String retryMessage = ChatStreamController.userFacingMessage(retries);
        assertFalse(retryMessage.contains("Retries"), "不得把框架内部的重试细节甩给用户，实际: " + retryMessage);
        assertTrue(retryMessage.contains("稍后重试"));
    }

    @Test
    @DisplayName("站41-01：★ 客户端断开不再等于「没答完」—— agent 答完了就记 COMPLETED")
    void clientGoneIsNotAnInterrupt() {
        // ★ 站 41 的核心口径：用户刷新页面只是【暂时不在看】，
        //   那一轮该跑完还是跑完 ⇒ 落库完整正文 + COMPLETED。
        //   （旧行为：断连就 finished.set(true) + 半截落库 ERROR
        //     ⇒ 实测库里只剩「我这」两个字，完整答案永远拿不到。）
        assertEquals("COMPLETED", ChatStreamController.finishReasonOf(false, "完整答复"),
                "agent 正常跑完 ⇒ 记 COMPLETED（哪怕客户端已经走了）");
        assertEquals("ERROR", ChatStreamController.finishReasonOf(true, "半截"),
                "agent 自己失败 ⇒ 记 ERROR");
        assertEquals("ERROR", ChatStreamController.finishReasonOf(false, ""),
                "终稿为空 ⇒ 仍然算「没答完」（站 14 的老规矩）");
        assertEquals("ERROR", ChatStreamController.finishReasonOf(false, null));
    }
}
