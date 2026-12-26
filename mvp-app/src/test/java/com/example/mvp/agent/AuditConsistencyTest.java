package com.example.mvp.agent;

import com.example.mvp.agent.MvpAgentFactory;
import com.example.mvp.agent.MvpTestFixtures;
import com.example.mvp.agent.api.ChatController;
import com.example.mvp.agent.api.ChatStreamController;
import com.example.mvp.agent.state.InMemoryAgentStateStore;
import com.example.mvp.core.common.Result;
import com.example.mvp.agent.config.AgentProperties;
import com.example.mvp.identity.audit.AuditSink;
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
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 14：<b>「落库审计内容 == 用户实际看到的脱敏输出」</b>的用例。
 *
 * <h3>这条契约为什么要有测试钉住</h3>
 * <p>审计表 {@code cs_audit_log} 从站 10 建好之后就<b>一直没有人写</b>；
 * 补上写入方以后，最容易出的错是「写进去的那份和用户看到的那份不是同一个东西」——
 * <b>而且不会报任何错</b>：审计行照样有，只是内容对不上，
 * 直到有人拿审计去复盘才发现。</p>
 *
 * <p>本类盯住三件事：</p>
 * <ol>
 *   <li><b>正常收尾</b>：审计 detail == 返回给用户的那份正文；</li>
 *   <li><b>中途出错</b>：审计 detail == 用户<b>已经看到</b>的那半截，
 *       且动作标成 {@code CHAT_REPLY_INTERRUPTED}（能区分「答完了」与「没答完」）；</li>
 *   <li><b>脱敏优先</b>：审计里不得出现原始手机号（用户看到的是掩码，审计也必须是掩码）。</li>
 * </ol>
 */
class AuditConsistencyTest {

    private static final String PHONE = "13800138000";
    private static final String MASKED = "138****8000";

    /** 记录审计写入的假实现（测试替身：窄端口，不引 Mockito）。 */
    private static final class RecordingAuditSink implements AuditSink {

        record Entry(String userId, String sessionId, String action, String detail) {
        }

        private final List<Entry> entries = new CopyOnWriteArrayList<>();

        @Override
        public void record(String userId, String sessionId, String action, String detail) {
            entries.add(new Entry(userId, sessionId, action, detail));
        }

        Entry first() {
            return entries.isEmpty() ? null : entries.get(0);
        }

        int size() {
            return entries.size();
        }
    }

    /** 一次性吐出固定文本的模型。 */
    private static final class TextModel implements Model {

        private final String text;

        private TextModel(String text) {
            this.text = text;
        }

        @Override
        public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools,
                                         GenerateOptions options) {
            return Flux.just(ChatResponse.builder()
                    .content(List.of(TextBlock.builder().text(text).build()))
                    .build());
        }

        @Override
        public String getModelName() {
            return "text";
        }
    }

    /** 先吐一段正文、再炸掉的模型 —— 用来造「中途出错」。 */
    private static final class FailingModel implements Model {

        private final String text;

        private FailingModel(String text) {
            this.text = text;
        }

        @Override
        public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools,
                                         GenerateOptions options) {
            return Flux.concat(
                    Flux.just(ChatResponse.builder()
                            .content(List.of(TextBlock.builder().text(text).build()))
                            .build()),
                    Flux.error(new RuntimeException("上游模型连接中断")));
        }

        @Override
        public String getModelName() {
            return "failing";
        }
    }

    /** 装配参数：<b>maxRetries=1</b>（只试一次）—— 免得重试把正文重复吐一遍。 */
    private static AgentProperties singleAttemptProps() {
        AgentProperties base = MvpTestFixtures.props();
        return new AgentProperties(
                base.maxIters(), 1, base.modelMaxAttempts(), base.modelTimeoutSeconds(),
                base.modelInitialBackoffMillis(), base.modelBackoffMultiplier(),
                base.useModelExecutionConfig(), base.conflictPolicy(), base.permissionMode(),
                base.deniedTools(), base.finalAnswerFilterEnabled());
    }

    private static MvpAgentFactory factory(Model model) {
        AgentProperties props = singleAttemptProps();
        return new MvpAgentFactory(model, props, MvpTestFixtures.governance(props),
                new InMemoryAgentStateStore());
    }

    /** 装一个会话服务（内存实现 + 真门）—— 与 {@code ChatStreamControllerTest} 同一套。 */
    private static com.example.mvp.identity.session.ChatSessionService chatSessionService() {
        return new com.example.mvp.identity.session.ChatSessionService(
                new com.example.mvp.identity.session.InMemoryChatMessageStore(),
                new com.example.mvp.identity.session.InMemoryChatSessionStore(),
                new com.example.mvp.core.concurrency.SessionLock(5),
                new com.example.mvp.core.concurrency.UserConcurrencyGate(5),
                new com.example.mvp.agent.config.ChatConfig.ChatProperties("memory", 5, 5, 20, "truncate", 30));
    }

    /** 模拟一个已通过鉴权的请求。 */
    private static jakarta.servlet.http.HttpServletRequest mockRequest(String userId) {
        org.springframework.mock.web.MockHttpServletRequest request =
                new org.springframework.mock.web.MockHttpServletRequest();
        request.setAttribute(com.example.mvp.identity.security.AuthInterceptor.ATTR_USER_ID, userId);
        request.setAttribute(com.example.mvp.identity.security.AuthInterceptor.ATTR_USERNAME, userId);
        return request;
    }

    private static jakarta.servlet.http.HttpServletResponse mockResponse() {
        return new org.springframework.mock.web.MockHttpServletResponse();
    }

    /** 等审计写入落地（SSE 是异步的）。 */
    private static void awaitAudit(RecordingAuditSink sink, long timeoutMillis) {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (sink.size() == 0 && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    // ------------------------------------------------------------------

    @Test
    @DisplayName("站14-17：同步出口 —— 审计 detail 就是返回给用户的那份正文")
    void syncAuditMatchesUserVisibleReply() {
        RecordingAuditSink sink = new RecordingAuditSink();
        ChatController controller = new ChatController(
                factory(new TextModel("您好，您的订单已发货。")), chatSessionService(), sink);

        Result<ChatController.ChatReply> result = controller.chat(
                new ChatController.ChatRequest(null, "我的订单到哪了"), mockRequest("demo"));

        assertNotNull(result);
        assertEquals(Result.SUCCESS_CODE, result.getCode());
        String visible = result.getData().reply();

        awaitAudit(sink, 2000);
        assertEquals(1, sink.size(), "应当写一条审计");
        assertEquals(visible, sink.first().detail(),
                "审计 detail 必须与用户实际看到的逐字一致");
        assertEquals("CHAT_REPLY", sink.first().action());
    }

    @Test
    @DisplayName("站14-18：同步出口 —— 审计里不得出现未脱敏的手机号")
    void syncAuditIsRedacted() {
        RecordingAuditSink sink = new RecordingAuditSink();
        ChatController controller = new ChatController(
                factory(new TextModel("您的手机号 " + PHONE + " 已登记。")), chatSessionService(), sink);

        Result<ChatController.ChatReply> result = controller.chat(
                new ChatController.ChatRequest(null, "我的手机号是" + PHONE), mockRequest("demo"));

        awaitAudit(sink, 2000);
        assertEquals(1, sink.size());
        assertFalse(sink.first().detail().contains(PHONE),
                "审计里不能出现原始手机号 —— 用户看到的是掩码，审计也必须是掩码");
        assertTrue(sink.first().detail().contains(MASKED));
        assertTrue(result.getData().reply().contains(MASKED));
    }

    @Test
    @DisplayName("站14-19：SSE 正常收尾 —— 审计 detail == 用户看到的那份正文")
    void sseAuditMatchesUserVisibleText() {
        RecordingAuditSink sink = new RecordingAuditSink();
        // ⚠️ 这条正文刻意【不含完成态断言】：站 57 的自我纠错会给「已发货」这类
        //   无据断言追加一句纠正 ⇒ 用户看到的那份就不再是模型原文了。
        //   完成态那一支由下面站57-30 那条用例盯。
        String text = "您好，正在为您查询订单信息，请稍等。";
        ChatStreamController controller = new ChatStreamController(
                factory(new TextModel(text)), chatSessionService(), sink, new com.example.mvp.identity.session.ChatTurnRegistry());

        controller.stream(new ChatStreamController.ChatRequest(null, "我的订单到哪了"),
                mockRequest("demo"), mockResponse());

        awaitAudit(sink, 5000);
        assertEquals(1, sink.size(), "应当写一条审计，实际: " + sink.size());
        assertEquals(text, sink.first().detail(),
                "审计 detail 必须与用户实际看到的逐字一致");
        assertEquals("CHAT_REPLY", sink.first().action());
        assertEquals("demo", sink.first().userId());
    }

    @Test
    @DisplayName("站57-30：SSE —— 模型说了无据的完成态时，审计（= 用户所见的那份）里带纠正说明")
    void sseAuditCarriesTheSelfCorrectionNotice() {
        RecordingAuditSink sink = new RecordingAuditSink();
        String text = "您好，您的订单已发货。";
        ChatStreamController controller = new ChatStreamController(
                factory(new TextModel(text)), chatSessionService(), sink, new com.example.mvp.identity.session.ChatTurnRegistry());

        controller.stream(new ChatStreamController.ChatRequest(null, "我的订单到哪了"),
                mockRequest("demo"), mockResponse());

        awaitAudit(sink, 5000);
        assertEquals(1, sink.size(), "应当写一条审计，实际: " + sink.size());
        String detail = sink.first().detail();
        assertTrue(detail.startsWith(text), "模型原话要保留（流式上可能已经到用户屏幕上了）：" + detail);
        assertTrue(detail.contains("更正"), "★ 站 57：无据的完成态断言 ⇒ 用户看到的那份要有纠正说明：" + detail);
    }

    @Test
    @DisplayName("站14-20：SSE 中途出错 —— 审计记的是用户已经看到的那半截，并标 INTERRUPTED")
    void sseInterruptedAuditRecordsWhatUserSaw() {
        RecordingAuditSink sink = new RecordingAuditSink();
        // 这段正文足够长 ⇒ 脱敏件的「尾部保持」会留下一段没出网的尾巴
        String text = "您好，我正在为您查询订单信息，请稍等";
        ChatStreamController controller = new ChatStreamController(
                factory(new FailingModel(text)), chatSessionService(), sink, new com.example.mvp.identity.session.ChatTurnRegistry());

        controller.stream(new ChatStreamController.ChatRequest(null, "我的订单到哪了"),
                mockRequest("demo"), mockResponse());

        awaitAudit(sink, 5000);
        assertEquals(1, sink.size(), "中断也要留痕，实际: " + sink.size());
        assertEquals("CHAT_REPLY_INTERRUPTED", sink.first().action(),
                "动作必须能区分「答完了」与「没答完」");
        String seen = sink.first().detail();
        assertTrue(text.startsWith(seen),
                "审计 detail 必须是用户已经看到的那半截（原文的前缀），实际: " + seen);
        assertTrue(seen.length() < text.length(),
                "流断了 ⇒ 用户没看到全文（脱敏件的尾部保持会留下一段没出网的尾巴），实际: " + seen);
    }

    @Test
    @DisplayName("站14-22：终稿为空 = 没答完 —— 记 INTERRUPTED（上游半截断流时的真实形态）")
    void emptyFinalReplyIsTreatedAsNotAnswered() {
        RecordingAuditSink sink = new RecordingAuditSink();
        // 【实测 8094】上游半截断流时，OpenAI 兼容客户端只打一行「Failed to parse SSE data」
        // 就把流当结束 ⇒ 框架「正常收尾」出一个空答复。
        // 这时审计若还记 CHAT_REPLY，合规复盘就看不出「这轮没答完」。
        ChatStreamController controller = new ChatStreamController(
                factory(new TextModel("")), chatSessionService(), sink, new com.example.mvp.identity.session.ChatTurnRegistry());

        controller.stream(new ChatStreamController.ChatRequest(null, "我的订单到哪了"),
                mockRequest("demo"), mockResponse());

        awaitAudit(sink, 5000);
        assertEquals(1, sink.size(), "应当写一条审计，实际: " + sink.size());
        assertEquals("CHAT_REPLY_INTERRUPTED", sink.first().action(),
                "空终稿必须记成「没答完」，否则数据上看不出这轮没答完");
    }

    @Test
    @DisplayName("站14-23：权威终稿优先 —— 有终稿用终稿，没终稿用累积的内容")
    void canonicalReplyPrefersFinalText() {
        assertEquals("终稿", ChatStreamController.canonicalReply("终稿", "累积的内容"),
                "有终稿时用终稿 —— 它才是治理链（脱敏 + 金额修正）改写后的那份");
        assertEquals("累积的内容", ChatStreamController.canonicalReply(null, "累积的内容"),
                "没有终稿时退回累积的内容 —— 那正是用户看到的");
        assertEquals("累积的内容", ChatStreamController.canonicalReply("   ", "累积的内容"),
                "空白终稿等同于没有终稿");
        assertEquals("", ChatStreamController.canonicalReply(null, null));
    }
}
