package com.example.mvp.controller;

import com.example.mvp.agent.MvpAgentFactory;
import com.example.mvp.agent.stream.OutboundFilter;
import com.example.mvp.security.AuthInterceptor;
import com.example.mvp.service.chatlog.ChatSessionService;
import io.agentscope.core.ReActAgent;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 流式出口（SSE）—— 把 Agent 的事件流转成用户可见的正文流。
 *
 * <h3>★ 站 9：SSE 路径上的并发控制有个【异步陷阱】</h3>
 * <p>同步端点里 {@code try (lease)} 很自然 —— 方法返回时流已经结束。
 * <b>但 SSE 不是</b>：方法返回 {@code SseEmitter} 时流<b>才刚开始</b>，
 * 真正的推送发生在<b>另一个线程</b>（{@code boundedElastic}）里。</p>
 *
 * <p>所以这里的租约<b>不能在方法返回时释放</b> ——
 * 必须挂到流的<b>三条收尾路径</b>上：正常完成 / 出错 / 客户端断开。
 * <b>漏掉任何一条，该用户的并发槽位就永久泄漏</b>，
 * 之后他的所有请求都会被「并发已达上限」拒绝。</p>
 *
 * <p><b>这是本站最容易写错的地方</b>，也是为什么 {@link ChatSessionService.Lease}
 * 的 {@code close()} 做成幂等的。</p>
 *
 * <h3>三条纪律（站 6/站 7 已定）</h3>
 * <ol>
 *   <li>Agent 调用必须离开 Tomcat 工作线程（{@code subscribeOn(boundedElastic())}）；</li>
 *   <li>出站过滤仍是同一个 {@link OutboundFilter} —— 不另写一套规则；</li>
 *   <li>收尾必须做 —— 三条路径都要 {@code emitter.complete()}。</li>
 * </ol>
 */
@RestController
public class ChatStreamController {

    private static final Logger log = LoggerFactory.getLogger(ChatStreamController.class);

    /** SSE 连接超时（毫秒）。0 = 不超时（Agent 推理时长不可预估）。 */
    static final long SSE_TIMEOUT_MILLIS = 0L;

    private final MvpAgentFactory agentFactory;
    private final ChatSessionService chatSessionService;

    public ChatStreamController(MvpAgentFactory agentFactory, ChatSessionService chatSessionService) {
        this.agentFactory = agentFactory;
        this.chatSessionService = chatSessionService;
    }

    /**
     * 流式问一句。
     *
     * @return SSE 发射器 —— 框架把 {@code send(...)} 的内容写进响应
     */
    @PostMapping(value = "/api/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@RequestBody ChatRequest request,
                             HttpServletRequest httpRequest) {
        String userId = AuthInterceptor.currentUserId(httpRequest);
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MILLIS);

        // ⚠️ done 只能发一次 —— 防止「正常收尾」与「异常收尾」两条路径都发
        AtomicBoolean finished = new AtomicBoolean(false);

        // ★ 站 11：会话号解析 + 归属校验（与同步出口共用 Service 里那一份）。
        //   失败时把错误帧推给前端，而不是让它干等 —— 与并发超限的处理方式一致。
        String sessionId;
        try {
            sessionId = chatSessionService.resolveWritableSession(request.sessionId(), userId);
        } catch (RuntimeException e) {
            sendError(emitter, e, finished, null, null);
            return emitter;
        }

        // 累积正文 —— done 帧要带完整答复。
        // ⚠️ 必须是【每次请求一份】的：不能做成字段，否则并发请求会互相污染。
        StringBuilder accumulated = new StringBuilder();

        // ★ 租约在这里拿，但【不能在方法返回时释放】—— 流还没结束。
        //   释放挂在下面三条收尾路径上（complete / error / 客户端断开）。
        ChatSessionService.Lease lease;
        try {
            lease = chatSessionService.open(userId, sessionId);
        } catch (RuntimeException e) {
            // 并发超限 / 等锁超时 —— 直接把错误推给前端，不让它干等超时
            sendError(emitter, e, finished, sessionId, null);
            return emitter;
        }

        // ★ 客户端主动断开（关页面/切路由）时也要释放租约，
        //   否则槽位泄漏。这是「第四条收尾路径」，最容易漏。
        emitter.onCompletion(() -> lease.close());
        emitter.onTimeout(() -> {
            log.debug("[sse] timeout, sessionId={}", sessionId);
            lease.close();
            emitter.complete();
        });
        emitter.onError(ex -> {
            log.debug("[sse] client error, sessionId={}: {}", sessionId, ex.getMessage());
            lease.close();
        });

        try {
            // ★ 阶段 B：会话行在首条消息时创建（幂等；不预创建空会话）。
            //   与同步出口同一处调用 —— 「能力不能只接在一条路上」。
            chatSessionService.ensureSession(sessionId, userId, request.message());
            chatSessionService.recordUser(sessionId, userId, request.message());

            ReActAgent agent = agentFactory.create(userId, sessionId);

            // ★ 复用【同一个】出站过滤纯函数 —— 这条链路上不允许出现第二套过滤实现。
            agent.streamEvents(request.message(), agentFactory.contextFor(userId, sessionId))
                    .transform(OutboundFilter::textDeltas)
                    // ⚠️ 关键：把订阅链挪出 Tomcat 工作线程
                    .subscribeOn(Schedulers.boundedElastic())
                    .subscribe(
                            delta -> send(emitter, SseFrame.delta(delta), accumulated, finished),
                            error -> sendError(emitter, error, finished, sessionId, lease),
                            () -> sendDone(emitter, accumulated, finished, sessionId, lease));
        } catch (Exception e) {
            // 装配阶段就失败（例如模型没配好）—— 也要把错误送出去并释放租约
            sendError(emitter, e, finished, sessionId, lease);
        }

        return emitter;
    }

    /** 把一帧推出去。 */
    private void send(SseEmitter emitter, SseFrame frame, StringBuilder accumulated,
                      AtomicBoolean finished) {
        if (finished.get()) {
            return;
        }
        try {
            emitter.send(SseEmitter.event().name(frame.eventName()).data(frame.payload()));
            // ⚠️ 累积必须在 send 成功之后 —— 否则客户端已断开的流还会污染累积文本
            if (frame.isDelta()) {
                accumulated.append(frame.deltaText());
            }
        } catch (IOException | IllegalStateException e) {
            // IOException = 客户端断开；IllegalStateException = 连接已超时或已关闭
            log.debug("[sse] send failed, stream closed: {}", e.getMessage());
            finished.set(true);
        }
    }

    /** 收尾帧：带完整答复与生效的会话号。 */
    private void sendDone(SseEmitter emitter, StringBuilder accumulated,
                          AtomicBoolean finished, String sessionId,
                          ChatSessionService.Lease lease) {
        if (!finished.compareAndSet(false, true)) {
            return;
        }
        String reply = accumulated.toString();
        // 落库：正文是【脱敏后】的（治理链在 Agent 内部）。
        // ★ userId 从租约里取 —— 回调跑在订阅线程上，拿不到 HttpServletRequest。
        if (lease != null) {
            try {
                chatSessionService.recordAssistant(lease.sessionId(), lease.userId(), reply, null);
            } catch (RuntimeException e) {
                log.warn("[sse] 落库失败 sessionId={}: {}", sessionId, e.getMessage());
            }
        }
        try {
            emitter.send(SseEmitter.event()
                    .name(SseFrame.EVENT_DONE)
                    .data(new SseFrame.DonePayload(sessionId, reply)));
        } catch (IOException | IllegalStateException e) {
            log.debug("[sse] send done failed: {}", e.getMessage());
        } finally {
            // ⚠️ 必须 complete —— 否则连接一直挂着占资源
            emitter.complete();
            // ★ 释放租约（onCompletion 也会调，close 幂等）
            if (lease != null) {
                lease.close();
            }
        }
    }

    /** 错误帧。 */
    private void sendError(SseEmitter emitter, Throwable error, AtomicBoolean finished,
                           String sessionId, ChatSessionService.Lease lease) {
        log.error("[sse] stream failed, sessionId={}", sessionId, error);
        if (!finished.compareAndSet(false, true)) {
            return;
        }
        try {
            String message = error.getMessage() == null ? "流式请求失败" : error.getMessage();
            emitter.send(SseEmitter.event()
                    .name(SseFrame.EVENT_ERROR)
                    .data(new SseFrame.ErrorPayload(message)));
        } catch (IOException | IllegalStateException e) {
            log.debug("[sse] send error failed: {}", e.getMessage());
        } finally {
            emitter.completeWithError(error);
            if (lease != null) {
                lease.close();
            }
        }
    }

    /** 请求体 —— 与同步出口同名字段，便于前端复用同一个类型。 */
    public record ChatRequest(String sessionId, String message) {
    }
}
