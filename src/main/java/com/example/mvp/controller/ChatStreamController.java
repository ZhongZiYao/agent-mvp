package com.example.mvp.controller;

import com.example.mvp.agent.MvpAgentFactory;
import com.example.mvp.agent.stream.OutboundFilter;
import com.example.mvp.security.AuthInterceptor;
import com.example.mvp.security.CurrentUserContext;
import com.example.mvp.service.chatlog.ChatSessionService;
import io.agentscope.core.ReActAgent;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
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

    /** ★ 站 17：结束原因 —— 正常收尾。 */
    static final String FINISH_COMPLETED = "COMPLETED";
    /** ★ 站 17：结束原因 —— 流式中途出错/断开（用户已看到的那半截会照常落库）。 */
    static final String FINISH_ERROR = "ERROR";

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
                             HttpServletRequest httpRequest,
                             HttpServletResponse httpResponse) {
        String userId = AuthInterceptor.currentUserId(httpRequest);
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MILLIS);
        // ★ 站 16：SSE 必须【逐帧 flush】。
        //   实测（8093）：不加 flush 时，全部帧在响应结束时一起到达（跨度 ~20ms），
        //   打字机效果完全消失 —— 原因是数据进了 Tomcat 的响应缓冲（默认 8KB），
        //   而我们的答复只有 1~2KB ⇒ 缓冲永远填不满 ⇒ 只能在响应结束时一次性吐给浏览器。
        //   ⚠️ 这是「服务端已经流式返回了，但被代理/容器缓存后再一次性吐给浏览器」，
        //   Nginx 部署时的经典坑（proxy_buffering off / proxy_cache off），
        //   在容器层就是这一行 flush。
        // ⚠️ done 只能发一次 —— 防止「正常收尾」与「异常收尾」两条路径都发
        AtomicBoolean finished = new AtomicBoolean(false);

        // ★ 站 11：会话号解析 + 归属校验（与同步出口共用 Service 里那一份）。
        //   失败时把错误帧推给前端，而不是让它干等 —— 与并发超限的处理方式一致。
        String sessionId;
        try {
            sessionId = chatSessionService.resolveWritableSession(request.sessionId(), userId);
        } catch (RuntimeException e) {
            sendError(emitter, httpResponse, e, finished, null, null, null);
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
            sendError(emitter, httpResponse, e, finished, sessionId, null, null);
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
                    // ★★ 站 16：把身份【显式】写进 Reactor Context。
                    //   为什么不能只靠自动上下文传播：SSE 端点返回 emitter 后请求就结束了，
                    //   AuthInterceptor#afterCompletion 会清掉 ThreadLocal；
                    //   而真正的订阅发生在 worker 线程上 —— 自动捕获拿到的就是空的。
                    //   ⇒ 异步出口上 DAO 层没有身份 ⇒ UserScopeLineHandler#require 抛异常
                    //   ⇒ 【所有工具查询全部失败】，模型只能对用户说「查不到」——
                    //   而同步出口正常。这正是「能力只接在一条路上」的异步变种。
                    //   contextWrite 写在链尾：它影响的是【上游】看到的 Context ⇒ 整条链都带着身份。
                    .contextWrite(ctx -> ctx.put(CurrentUserContext.CONTEXT_KEY, userId))
                    .subscribe(
                            delta -> send(emitter, httpResponse, SseFrame.delta(delta), accumulated, finished),
                            error -> sendError(emitter, httpResponse, error, finished, sessionId, lease, accumulated),
                            () -> sendDone(emitter, httpResponse, accumulated, finished, sessionId, lease));
        } catch (Exception e) {
            // 装配阶段就失败（例如模型没配好）—— 也要把错误送出去并释放租约
            sendError(emitter, httpResponse, e, finished, sessionId, lease, accumulated);
        }

        return emitter;
    }

    /** 把一帧推出去（并 flush，让它【立刻】出网）。 */
    private void send(SseEmitter emitter, HttpServletResponse httpResponse, SseFrame frame,
                      StringBuilder accumulated,
                      AtomicBoolean finished) {
        if (finished.get()) {
            return;
        }
        try {
            emitter.send(SseEmitter.event().name(frame.eventName()).data(frame.payload()));
            // ★ 站 16：逐帧 flush —— 没有它，数据会卡在容器的响应缓冲里（默认 8KB），
            //   答复只有 1~2KB ⇒ 永远填不满 ⇒ 只能在响应结束时一次性吐给浏览器（打字机效果消失）。
            flush(httpResponse);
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

    /**
     * 把响应缓冲里的数据立刻推给客户端。
     *
     * <p><b>为什么必须显式 flush</b>：容器（Tomcat）的响应输出缓冲默认 8KB，
     * 我们的答复只有 1~2KB ⇒ 缓冲永远填不满 ⇒ 数据全部压到响应结束时才出网。
     * 这就是「服务端明明是流式的，浏览器却一次性收到」的经典原因
     * （Nginx 部署时的对应物是 {@code proxy_buffering off}）。</p>
     */
    private static void flush(HttpServletResponse httpResponse) {
        if (httpResponse == null) {
            return;
        }
        try {
            httpResponse.flushBuffer();
        } catch (IOException | IllegalStateException e) {
            // 客户端已断开：忽略（send 那一层已经处理过同样的情况）
            log.debug("[sse] flush failed: {}", e.getMessage());
        }
    }

    /** 收尾帧：带完整答复与生效的会话号。 */
    private void sendDone(SseEmitter emitter, HttpServletResponse httpResponse, StringBuilder accumulated,
                          AtomicBoolean finished, String sessionId,
                          ChatSessionService.Lease lease) {
        if (!finished.compareAndSet(false, true)) {
            return;
        }
        String reply = accumulated.toString();
        // 落库：正文是【脱敏后】的（治理链在 Agent 内部）。
        // ★ userId 从租约里取 —— 回调跑在订阅线程上，拿不到 HttpServletRequest。
        // ★ 站 17：finish_reason 记「正常收尾」—— 之前一直传 null，
        //   结果库里分不清「正常答完」与「中途断了」。
        if (lease != null) {
            try {
                chatSessionService.recordAssistant(lease.sessionId(), lease.userId(), reply, FINISH_COMPLETED);
            } catch (RuntimeException e) {
                log.warn("[sse] 落库失败 sessionId={}: {}", sessionId, e.getMessage());
            }
        }
        try {
            emitter.send(SseEmitter.event()
                    .name(SseFrame.EVENT_DONE)
                    .data(new SseFrame.DonePayload(sessionId, reply)));
            flush(httpResponse);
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

    /**
     * 错误帧。
     *
     * <p><b>★ 站 17：出错/中断时也要把【用户已经看到的那半截】落库</b>——
     * 否则库里没有这次对话的任何痕迹，回看与审计都缺一段。
     * 已出网的字节无法撤回（这是流式的固有性质），
     * 所以能做的只有：<b>如实留痕 + 标记结束原因</b>，
     * 让「这轮没答完」这件事在数据上可见。</p>
     */
    private void sendError(SseEmitter emitter, HttpServletResponse httpResponse, Throwable error,
                           AtomicBoolean finished, String sessionId, ChatSessionService.Lease lease,
                           StringBuilder accumulated) {
        log.error("[sse] stream failed, sessionId={}", sessionId, error);
        if (!finished.compareAndSet(false, true)) {
            return;
        }
        // ★ 已出网的部分落库（finish_reason=ERROR ⇒ 「这轮中途断了」）
        if (lease != null) {
            try {
                String partial = accumulated == null ? "" : accumulated.toString();
                chatSessionService.recordAssistant(lease.sessionId(), lease.userId(), partial, FINISH_ERROR);
            } catch (RuntimeException e) {
                log.warn("[sse] 中断落库失败 sessionId={}: {}", sessionId, e.getMessage());
            }
        }
        try {
            // ★ 站 17：流式错误对用户只给一句话，技术细节只进日志。
            //   （同步出口的 GlobalExceptionHandler 早就是这么做的，SSE 路径此前是漏的。）
            String message = userFacingMessage(error);
            emitter.send(SseEmitter.event()
                    .name(SseFrame.EVENT_ERROR)
                    .data(new SseFrame.ErrorPayload(message)));
            flush(httpResponse);
        } catch (IOException | IllegalStateException e) {
            log.debug("[sse] send error failed: {}", e.getMessage());
        } finally {
            emitter.completeWithError(error);
            if (lease != null) {
                lease.close();
            }
        }
    }

    /**
     * ★ 站 17：把技术异常收敛成一句用户看得懂的话。
     *
     * <p><b>为什么需要</b>：实测撞到过一次 —— 模型 API 返回 401 时，
     * 前端气泡里直接显示了整段
     * {@code HTTP transport error during streaming: ... {"type":"error",...}}。
     * 三个问题：① 用户看不懂 ② 界面被原始报文撑得很难看
     * ③ <b>把内部实现细节泄露给了终端用户</b>。</p>
     *
     * <p>判定方式：消息里出现 HTTP 状态码 / JSON / URL / 异常类名 ⇒ 判定为技术细节 ⇒ 收敛；
     * 业务异常（「并发已达上限」这类）原样保留 —— 它对用户是有意义的。</p>
     */
    static String userFacingMessage(Throwable error) {
        String raw = error == null ? null : error.getMessage();
        if (raw == null || raw.isBlank()) {
            return "服务暂时不可用，请稍后重试";
        }
        boolean technical = raw.contains("HTTP") || raw.contains("{\"")
                || raw.contains("http://") || raw.contains("https://")
                || raw.contains("Exception") || raw.contains("at io.")
                || raw.contains("at java.") || raw.contains("Response body");
        return technical ? "服务暂时不可用，请稍后重试" : raw;
    }

    /** 请求体 —— 与同步出口同名字段，便于前端复用同一个类型。 */
    public record ChatRequest(String sessionId, String message) {
    }
}
