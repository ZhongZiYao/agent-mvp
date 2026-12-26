package com.example.mvp.controller;

import java.util.Objects;

/**
 * SSE 帧 —— <b>一帧的结构化表示</b>。
 *
 * <h3>为什么要抽出来（而不是在 Controller 里直接 send）</h3>
 * <p>MVC 的 {@link org.springframework.web.servlet.mvc.method.annotation.SseEmitter}
 * 是「<b>推出去就没了</b>」的模型：帧一旦 send 就写进响应流，
 * <b>测试没法回头断言它发了什么</b>。</p>
 *
 * <p>WebFlux 版没这个问题 —— 返回的是 {@code Flux<ServerSentEvent>}，
 * 测试直接 {@code collectList().block()} 就能拿到全部帧。
 * <b>换到 MVC 后这个「可观测性」丢了</b>，所以要把「帧是什么」从「怎么发」里拆出来：</p>
 * <ul>
 *   <li>{@link #eventName()} —— 帧的事件名（delta / done / error）；</li>
 *   <li>{@link #payload()} —— 帧的负载（一个 record）。</li>
 * </ul>
 *
 * <p>这样：<b>测试断言 {@code SseFrame}，Controller 负责把它变成 SSE 帧发出去</b>。
 * 两条职责分开，各自都能独立验证。</p>
 *
 * <p><b>⚠️ 为什么不反射 emitter 的私有字段</b>：那是「测试耦合实现细节」——
 * Spring 换个版本字段名就变了，测试跟着碎。
 * <b>抽一个自己的值对象，比反射干净得多，也比引入 MockMvc 轻得多</b>
 * （MockMvc 会拉进一整套测试栈，而本项目的纪律是「零外部依赖、不联网」）。</p>
 *
 * @param eventName 事件名
 * @param payload   负载
 */
public record SseFrame(String eventName, Object payload) {

    /** 事件名：正文增量。 */
    public static final String EVENT_DELTA = "delta";

    /** 事件名：正常收尾。 */
    public static final String EVENT_DONE = "done";

    /** 事件名：错误。 */
    public static final String EVENT_ERROR = "error";

    public SseFrame {
        Objects.requireNonNull(eventName, "eventName 不能为 null");
        Objects.requireNonNull(payload, "payload 不能为 null");
    }

    /** 正文增量帧。 */
    public static SseFrame delta(String text) {
        return new SseFrame(EVENT_DELTA, new DeltaPayload(text, null, null));
    }

    /**
     * ★ 站 41：正文增量帧（<b>带上生效的会话号</b>）。
     *
     * <p>【为什么要提前带】会话号是服务端在【第一条消息】时生成的，
     * 而它原先只在 {@code done} 帧里回传 ⇒ 用户在回复生成中刷新页面，
     * 前端就<b>永远拿不到</b>这个会话号 ⇒ 刷新回来恢复的是「上一个成功会话」，
     * 刚才那一轮根本看不到（实测：库里那一轮是完整的，界面上却找不到）。</p>
     * <p>⇒ 第一帧就带上 ⇒ 前端立刻落盘 ⇒ 刷新后能回到同一轮。</p>
     */
    public static SseFrame delta(String text, String sessionId) {
        return new SseFrame(EVENT_DELTA, new DeltaPayload(text, sessionId, null));
    }

    /**
     * ★ 站 42：正文增量帧（<b>带会话号 + turn 号</b>）。
     *
     * <p>turn 号是续订的钥匙：刷新后前端凭 {@code (turnId, lastEventId)}
     * 调续订端点，服务端把这一轮<b>已经产生的帧重放一遍</b>、再接上实时推送
     * ⇒ 用户看到的是「接着流」，而不是「重新拉历史看到最终答复」。</p>
     */
    public static SseFrame delta(String text, String sessionId, String turnId) {
        return new SseFrame(EVENT_DELTA, new DeltaPayload(text, sessionId, turnId));
    }

    /** 正常收尾帧。 */
    public static SseFrame done(String sessionId, String reply) {
        return new SseFrame(EVENT_DONE, new DonePayload(sessionId, reply));
    }

    /** 错误帧。 */
    public static SseFrame error(String message) {
        return new SseFrame(EVENT_ERROR, new ErrorPayload(message));
    }

    /** 是否是 delta 帧。 */
    public boolean isDelta() {
        return EVENT_DELTA.equals(eventName);
    }

    /** 是否是 done 帧。 */
    public boolean isDone() {
        return EVENT_DONE.equals(eventName);
    }

    /** 是否是 error 帧。 */
    public boolean isError() {
        return EVENT_ERROR.equals(eventName);
    }

    /** 取 delta 帧的文本；不是 delta 帧时返回 {@code null}。 */
    public String deltaText() {
        return payload instanceof DeltaPayload d ? d.text() : null;
    }

    /** 取 done 帧的完整答复；不是 done 帧时返回 {@code null}。 */
    public String doneReply() {
        return payload instanceof DonePayload d ? d.reply() : null;
    }

    /**
     * 正文增量帧。
     *
     * @param text      正文增量
     * @param sessionId 生效的会话号（★ 站 41：可以提前带 ⇒ 刷新后能回到同一轮；旧帧没有 ⇒ null）
     * @param turnId    这一轮的 turn 号（★ 站 42：续订用 —— 刷新后凭它 + lastEventId 接回同一条流）
     */
    public record DeltaPayload(String text, String sessionId, String turnId) {
    }

    /** 收尾帧的负载。 */
    public record DonePayload(String sessionId, String reply) {
    }

    /** 错误帧的负载。 */
    public record ErrorPayload(String message) {
    }
}
