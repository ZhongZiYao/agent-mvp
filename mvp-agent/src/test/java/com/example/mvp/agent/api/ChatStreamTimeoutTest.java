package com.example.mvp.agent.api;

import com.example.mvp.identity.session.ChatTurnRegistry;
import com.example.mvp.identity.audit.AuditSink;
import com.example.mvp.identity.session.ChatSessionService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ★ 站 32：<b>SSE 超时收尾</b>。
 *
 * <p><b>背景</b>：原来的 {@code onTimeout} 回调只有
 * {@code lease.close(); emitter.complete();} —— <b>一个帧都不发</b>。
 * 而前端只在收到 {@code done} / {@code error} 帧时才改气泡状态
 * ⇒ 超时后客户端收到的是「既没有 done 帧、也没有 error 帧的正常 EOF」
 * ⇒ <b>气泡永远停在「正在输入」，用户看不到任何提示</b>。</p>
 *
 * <p>⚠️ 当前配置 {@code SSE_TIMEOUT_MILLIS = 0}（不超时）⇒ 这条路径不触发；
 * 本类钉住的是「一旦把超时改成非 0，它也是对的」。</p>
 */
class ChatStreamTimeoutTest {

    private static final String SESSION = "s-1";
    private static final String USER = "u-1";

    /** ★ Mockito 的重载坑：{@code send(Object)} 与 {@code send(SseEventBuilder)} 是两个方法，
     *  verify 必须用【实际调用的那个签名】，否则永远「zero interactions」。 */
    private static ArgumentCaptor<SseEmitter.SseEventBuilder> frameCaptor() {
        return ArgumentCaptor.forClass(SseEmitter.SseEventBuilder.class);
    }

    private static ChatSessionService.Lease lease() {
        ChatSessionService.Lease lease = mock(ChatSessionService.Lease.class);
        when(lease.userId()).thenReturn(USER);
        when(lease.sessionId()).thenReturn(SESSION);
        return lease;
    }

    @Test
    @DisplayName("★ 超时必须发一个 error 帧（否则前端气泡永远停在「正在输入」）")
    void timeoutSendsErrorFrame() throws Exception {
        SseEmitter emitter = mock(SseEmitter.class);
        ChatSessionService sessionService = mock(ChatSessionService.class);
        AuditSink auditSink = mock(AuditSink.class);
        ChatTurnRegistry registry = new ChatTurnRegistry();
        ChatStreamController controller = new ChatStreamController(null, sessionService, auditSink, registry);

        String turnId = registry.openTurn(USER, SESSION);
        ChatTurnRegistry.Turn turn = registry.turn(turnId);
        registry.subscribe(turn, emitter, 0L, () -> { }, () -> { });

        controller.handleTimeout(turn, turnId, emitter, null, new AtomicBoolean(false),
                new StringBuffer("用户已经看到的半截"), SESSION, lease(), new AtomicBoolean(false));

        ArgumentCaptor<SseEmitter.SseEventBuilder> sent = frameCaptor();
        verify(emitter).send(sent.capture());
        // ★ SseEventBuilder 没有覆写 toString ⇒ 要用 build() 拿到真正的帧内容。
        //   build() 返回的是【多个】DataWithMediaType：
        //     ① "event:error\ndata:" 这个前缀（StringBuilder）
        //     ② 负载对象本身（ErrorPayload，序列化发生在真正发送时）
        //   ⇒ 前缀断「帧名」，负载要单独找。
        var parts = sent.getValue().build();
        String prefix = parts.iterator().next().getData().toString();
        assertTrue(prefix.contains("event:error"), "必须发 error 帧，实际: " + prefix);
        SseFrame.ErrorPayload payload = null;
        for (var part : parts) {
            if (part.getData() instanceof SseFrame.ErrorPayload p) {
                payload = p;
            }
        }
        assertTrue(payload != null, "error 帧的负载应是 ErrorPayload");
        assertEquals(ChatStreamController.SSE_TIMEOUT_MESSAGE, payload.message(),
                "error 帧要带上超时提示");
    }

    @Test
    @DisplayName("★ 超时也要如实留痕（这轮没答完，库里要看得出来）")
    void timeoutRecordsInterruption() {
        SseEmitter emitter = mock(SseEmitter.class);
        ChatSessionService sessionService = mock(ChatSessionService.class);
        AuditSink auditSink = mock(AuditSink.class);
        ChatTurnRegistry registry = new ChatTurnRegistry();
        ChatStreamController controller = new ChatStreamController(null, sessionService, auditSink, registry);
        ChatSessionService.Lease lease = lease();

        String turnId = registry.openTurn(USER, SESSION);
        ChatTurnRegistry.Turn turn = registry.turn(turnId);
        registry.subscribe(turn, emitter, 0L, () -> { }, () -> { });

        controller.handleTimeout(turn, turnId, emitter, null, new AtomicBoolean(false),
                new StringBuffer("半截"), SESSION, lease, new AtomicBoolean(false));

        // ★ 站 58：落库多带一个「出处证据」参数（这条路径没有检索 ⇒ 证据为 null）
        verify(sessionService).recordAssistant(SESSION, USER, "半截", ChatStreamController.FINISH_ERROR, null);
        verify(auditSink).record(USER, SESSION, ChatStreamController.AUDIT_INTERRUPTED, "半截");
        verify(lease).close();
        verify(emitter).complete();
    }

    @Test
    @DisplayName("★ emitter 的收尾只发生一次（超时路径与收尾路径可能同时到达）")
    void completesOnlyOnce() throws Exception {
        SseEmitter emitter = mock(SseEmitter.class);
        ChatSessionService sessionService = mock(ChatSessionService.class);
        AuditSink auditSink = mock(AuditSink.class);
        ChatTurnRegistry registry = new ChatTurnRegistry();
        ChatStreamController controller = new ChatStreamController(null, sessionService, auditSink, registry);

        AtomicBoolean finished = new AtomicBoolean(false);
        AtomicBoolean completed = new AtomicBoolean(false);

        String turnId = registry.openTurn(USER, SESSION);
        ChatTurnRegistry.Turn turn = registry.turn(turnId);
        registry.subscribe(turn, emitter, 0L, () -> { }, () -> { });

        controller.handleTimeout(turn, turnId, emitter, null, finished, new StringBuffer("半截"),
                SESSION, lease(), completed);
        controller.handleTimeout(turn, turnId, emitter, null, finished, new StringBuffer("半截"),
                SESSION, lease(), completed);

        verify(emitter, times(1)).complete();
        // 第二次不该再发帧、也不该再落库（finished 已经置位）
        verify(emitter, times(1)).send(any(SseEmitter.SseEventBuilder.class));
        verify(sessionService, times(1)).recordAssistant(eq(SESSION), eq(USER), any(), any(), any());
    }

    @Test
    @DisplayName("★ 超时提示是一句人话（不是技术细节）")
    void timeoutMessageIsUserFacing() {
        assertEquals("响应超时，请重试", ChatStreamController.SSE_TIMEOUT_MESSAGE);
        assertTrue(!ChatStreamController.SSE_TIMEOUT_MESSAGE.contains("Exception"));
        assertTrue(!ChatStreamController.SSE_TIMEOUT_MESSAGE.contains("timeout"));
    }
}
