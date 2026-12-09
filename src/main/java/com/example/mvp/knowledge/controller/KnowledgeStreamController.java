package com.example.mvp.knowledge.controller;

import com.example.mvp.knowledge.mq.KnowledgeDocumentEventBus;
import com.example.mvp.knowledge.vo.KnowledgeDocumentVO;
import com.example.mvp.security.RequireAdmin;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * ★ 站 29：<b>文档状态的 SSE 推送</b>（上传后前端不用轮询）。
 *
 * <h3>★ 为什么用 {@code SseEmitter} 而不是 WebFlux 的 {@code Flux}</h3>
 * <p>本站是 <b>Spring MVC</b>（站 7 的技术栈调整）⇒ 流式响应就用
 * {@code org.springframework.web.servlet.mvc.method.annotation.SseEmitter}，
 * 与 H5 的聊天流同一套（站 16 的做法）。</p>
 *
 * <h3>⚠️ 前端必须用 fetch + ReadableStream，不能用 EventSource</h3>
 * <p>{@code EventSource} <b>不能自定义请求头</b> ⇒ 带不了 {@code Authorization}
 * ⇒ 这个端点会被鉴权拦截器挡下。H5 的聊天流早就有这个约束（{@code api/chatStream.ts} 的注释
 * 里写着），admin 端照抄那条做法即可。</p>
 */
@RestController
@ConditionalOnProperty(name = "mvp.knowledge.enabled", havingValue = "true")
@RequestMapping("/api/knowledge")
@RequireAdmin
public class KnowledgeStreamController {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeStreamController.class);

    /** SSE 连接的存活时间：0 = 不超时（浏览器断开时靠 onCompletion 清理）。 */
    private static final long TIMEOUT_MILLIS = 0L;

    private final KnowledgeDocumentEventBus eventBus;

    public KnowledgeStreamController(KnowledgeDocumentEventBus eventBus) {
        this.eventBus = eventBus;
    }

    /**
     * 订阅文档状态变化。
     *
     * <p>帧格式：{@code event: document} + {@code data: <KnowledgeDocumentVO 的 JSON>}。
     * 前端收到后按 docId 合并进列表。</p>
     */
    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream() {
        SseEmitter emitter = new SseEmitter(TIMEOUT_MILLIS);
        AtomicBoolean closed = new AtomicBoolean(false);
        AutoCloseable subscription = eventBus.subscribe(document -> {
            if (closed.get()) {
                return;
            }
            try {
                emitter.send(SseEmitter.event()
                        .name("document")
                        .data(document, MediaType.APPLICATION_JSON));
            } catch (IOException | IllegalStateException e) {
                // 客户端断开 ⇒ 结束这条流（不抛出去：抛了也没人接）
                closed.set(true);
                emitter.complete();
            }
        });
        Runnable cleanup = () -> {
            closed.set(true);
            try {
                subscription.close();
            } catch (Exception e) {
                log.debug("[knowledge] 取消订阅失败：{}", e.getMessage());
            }
        };
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(error -> cleanup.run());
        // ★ 先发一条「连上了」的握手帧 ⇒ 前端能立刻确认通道已建立（而不是干等第一条业务帧）
        try {
            emitter.send(SseEmitter.event().name("ready").data("ok"));
        } catch (IOException | IllegalStateException e) {
            emitter.complete();
        }
        return emitter;
    }
}
