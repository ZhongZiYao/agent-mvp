package com.example.mvp.controller;

import com.example.mvp.agent.MvpAgentFactory;
import com.example.mvp.agent.OutboundFilter;
import io.agentscope.core.ReActAgent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 流式出口（SSE）—— <b>把 Agent 的事件流转成用户可见的正文流</b>。
 *
 * <h3>★ 站 7：WebFlux → Spring MVC 后，这里是全项目改动最大的一处</h3>
 *
 * <p><b>WebFlux 版</b>：方法直接返回 {@code Flux<ServerSentEvent>}，
 * 框架负责订阅与写响应 —— 管道是现成的。</p>
 *
 * <p><b>MVC 版</b>：{@link SseEmitter} 是「<b>我这边手动往里推</b>」的模型 ——
 * 框架只负责把 {@code emitter.send(...)} 的内容写进响应，<b>不负责订阅</b>。
 * 所以要自己完成：<b>订阅 → 逐条推 → 结束/出错时收尾</b>。</p>
 *
 * <h3>三条纪律（换栈后最容易踩的三个坑）</h3>
 * <ol>
 *   <li><b>Agent 调用必须离开 Tomcat 工作线程</b>：
 *       {@code subscribeOn(Schedulers.boundedElastic())}。
 *       <b>⚠️ 换栈后这条从「会报错」变成了「不会报错但会拖垮服务」</b> ——
 *       MVC 的工作线程不是 Reactor 的 event-loop，{@code .block()} 不会抛异常，
 *       于是模型调用安静地占住 Tomcat 线程，攒够线程池就全面不可用。
 *       <b>这是换栈之后最危险的一处：问题从「立刻炸」变成了「慢慢坏」。</b></li>
 *   <li><b>出站过滤仍是同一个 {@link OutboundFilter}</b>：
 *       <b>不能因为换了 Web 栈就另写一套过滤规则</b> ——
 *       customer_work 踩过「早期只有流式做过滤、非流式命中缓存时原文直出」的坑，
 *       根因正是两套规则。</li>
 *   <li><b>收尾必须做</b>：流结束、抛错、客户端断开，
 *       三条路径都要 {@code emitter.complete()}，
 *       否则连接会一直挂着到超时，<b>占着资源</b>。</li>
 * </ol>
 *
 * <h3>帧格式</h3>
 * <pre>
 * event: delta   data:{"text":"..."}              ← 正文增量（已脱敏）
 * event: done    data:{"sessionId":"...","reply":"..."}
 * event: error   data:{"message":"..."}
 * </pre>
 */
@RestController
public class ChatStreamController {

    private static final Logger log = LoggerFactory.getLogger(ChatStreamController.class);

    /** 演示用固定用户 id —— 与同步出口同一口径。 */
    static final String DEMO_USER_ID = "demo";

    /**
     * SSE 连接超时（毫秒）。
     *
     * <p>0 = 不超时（由服务端与客户端自行决定何时关闭）。
     * <b>Agent 的推理时长不可预估</b>，写死一个短超时会把正常的长回答掐断。</p>
     */
    static final long SSE_TIMEOUT_MILLIS = 0L;

    private final MvpAgentFactory agentFactory;

    public ChatStreamController(MvpAgentFactory agentFactory) {
        this.agentFactory = agentFactory;
    }

    /**
     * 流式问一句。
     *
     * @return SSE 发射器 —— 框架把 {@code send(...)} 的内容写进响应
     */
    @PostMapping(value = "/api/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@RequestBody ChatRequest request) {
        String sessionId = resolveSessionId(request.sessionId());
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MILLIS);

        // ⚠️ done 只能发一次 —— 防止「正常收尾」与「异常收尾」两条路径都发。
        AtomicBoolean finished = new AtomicBoolean(false);

        // 累积正文 —— done 帧要带完整答复。
        // ⚠️ 必须是【每次请求一份】的：WebFlux 版用 concatWith(Flux.defer(...)) 在订阅时新建，
        //    MVC 版改成手动 subscribe 后，就要在方法里 new 一个 —— 不能做成字段，
        //    否则并发请求会互相污染对方的答复文本。
        StringBuilder accumulated = new StringBuilder();

        try {
            ReActAgent agent = agentFactory.create(DEMO_USER_ID, sessionId);

            // ★ 复用【同一个】出站过滤纯函数：丢子智能体事件、只取正文增量、无增量时用最终结果兜底。
            //   这条链路上【不允许】出现第二套过滤实现。
            agent.streamEvents(request.message(), agentFactory.contextFor(DEMO_USER_ID, sessionId))
                    .transform(OutboundFilter::textDeltas)
                    // ⚠️ 关键：把订阅链挪出 Tomcat 工作线程。
                    //    少了这一行，模型调用会占住 Tomcat 线程直到流结束。
                    .subscribeOn(Schedulers.boundedElastic())
                    .subscribe(
                            delta -> send(emitter, SseFrame.delta(delta), accumulated, finished),
                            error -> sendError(emitter, error, finished, sessionId),
                            () -> sendDone(emitter, accumulated, finished, sessionId));
        } catch (Exception e) {
            // 装配阶段就失败（例如模型没配好）—— 也要把错误送出去，
            // 否则前端只能等超时。
            sendError(emitter, e, finished, sessionId);
        }

        return emitter;
    }

    /**
     * 把一帧推出去。
     *
     * @param frame       帧（事件名 + 负载）
     * @param accumulated 正文累积器（delta 帧用）
     * @param finished    是否已收尾
     */
    private void send(SseEmitter emitter, SseFrame frame, StringBuilder accumulated,
                      AtomicBoolean finished) {
        if (finished.get()) {
            return;
        }
        try {
            emitter.send(SseEmitter.event().name(frame.eventName()).data(frame.payload()));
            // ⚠️ 累积必须在 send 成功之后 —— 否则客户端已断开的流还会污染累积文本。
            if (frame.isDelta()) {
                accumulated.append(frame.deltaText());
            }
        } catch (IOException | IllegalStateException e) {
            // IOException = 客户端断开；IllegalStateException = 连接已超时或已关闭。
            // 两种情况都意味着「这条流结束了」⇒ 标记完成，后续帧不再发。
            log.debug("[sse] send failed, stream closed: {}", e.getMessage());
            finished.set(true);
        }
    }

    /** 收尾帧：带完整答复与生效的会话号。 */
    private void sendDone(SseEmitter emitter, StringBuilder accumulated,
                          AtomicBoolean finished, String sessionId) {
        if (!finished.compareAndSet(false, true)) {
            return;
        }
        try {
            emitter.send(SseEmitter.event()
                    .name(SseFrame.EVENT_DONE)
                    .data(new SseFrame.DonePayload(sessionId, accumulated.toString())));
        } catch (IOException | IllegalStateException e) {
            log.debug("[sse] send done failed: {}", e.getMessage());
        } finally {
            // ⚠️ 必须 complete —— 否则连接一直挂着占资源。
            emitter.complete();
        }
    }

    /** 错误帧。 */
    private void sendError(SseEmitter emitter, Throwable error, AtomicBoolean finished, String sessionId) {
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
        }
    }

    /**
     * 会话号：与同步出口<b>同一套口径</b> —— 前端传了就沿用，没传就新建。
     *
     * <p>⚠️ 不能写死常量 —— 框架按 {@code (userId, sessionId)} 缓存对话状态，
     * 写死等于所有访客共用一份历史。</p>
     */
    private String resolveSessionId(String requested) {
        if (requested != null && !requested.isBlank()) {
            return requested.trim();
        }
        return DEMO_USER_ID + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    /** 请求体 —— 与同步出口同名字段，便于前端复用同一个类型。 */
    public record ChatRequest(String sessionId, String message) {
    }
}
