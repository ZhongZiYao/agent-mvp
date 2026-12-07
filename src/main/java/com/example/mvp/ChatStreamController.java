package com.example.mvp;

import com.example.mvp.agent.MvpAgentFactory;
import com.example.mvp.agent.OutboundFilter;
import io.agentscope.core.ReActAgent;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

import java.util.UUID;

/**
 * 站 6：<b>流式出口（SSE）</b> —— 把 Agent 的事件流转成用户可见的正文流。
 *
 * <h3>这一站要解决的三个问题</h3>
 * <ol>
 *   <li><b>出站过滤必须复用</b> —— 同步与流式两条出口<b>共用同一个</b>
 *       {@link OutboundFilter}，不另写一套规则。
 *       这不是风格问题：customer_work 反复踩过「非流式路径漏了出站过滤」的坑
 *       （早期只有流式做过滤，命中缓存时原文直出）。</li>
 *   <li><b>治理必须在流式路径上生效</b> —— 治理中间件挂在 Agent 内部，
 *       所以 {@code streamEvents()} 出来的内容<b>已经</b>脱敏过了。
 *       ⚠️ 站 4 挖出的漏洞正是「治理只接在同步出口上」；
 *       本站的回归测试 {@code OutboundStreamGovernanceTest} 专门钉这一条。</li>
 *   <li><b>禁止 block()</b> —— SSE 端点跑在 Netty 事件循环线程上，
 *       {@code .block()} 会卡死整条 IO 线程。同步出口同理。</li>
 * </ol>
 *
 * <h3>为什么用 SSE 而不是 WebSocket</h3>
 * <p>站 4 已经结清过一个结论：SSE <b>没有受理回执</b>，
 * 幂等命中在前端<b>看不出来</b> ⇒ 客服场景必须选 WebSocket。
 * <b>但那是客服场景的结论</b> —— 它要的是「一条消息是否被受理」的确定性回执。
 * 本项目是 demo：单向正文流 + 浏览器原生支持 + 无需自定义帧协议 ⇒ SSE 够用且更简单。</p>
 *
 * <h3>帧格式（刻意做成最小协议）</h3>
 * <pre>
 * event: delta   data: {"text":"..."}             ← 正文增量（已脱敏）
 * event: done    data: {"sessionId":"..","reply":"完整答复"}
 * event: error   data: {"message":"..."}
 * </pre>
 * <p>前端只需按 {@code event} 字段分派 —— 不需要解析 JSON 里的类型标记。</p>
 */
@RestController
public class ChatStreamController {

    /** 演示用固定用户 id —— 与同步出口保持同一口径。 */
    static final String DEMO_USER_ID = "demo";

    private final MvpAgentFactory agentFactory;

    public ChatStreamController(MvpAgentFactory agentFactory) {
        this.agentFactory = agentFactory;
    }

    /**
     * 流式问一句。
     *
     * <p>⚠️ <b>没有 {@code .block()}</b>：SSE 端点在 Netty event-loop 上，
     * 阻塞会卡死整条 IO 线程（{@link ChatController} 里记着这个坑的原始报错）。</p>
     */
    @PostMapping(value = "/api/chat/stream",
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<Object>> stream(@RequestBody ChatRequest request) {
        String sessionId = resolveSessionId(request.sessionId());

        // 累积完整答复 —— 放在订阅时新建（Flux.defer 内），不能是方法级字段：
        // 否则并发请求会互相污染对方的答复文本。
        return Flux.defer(() -> {
                    StringBuilder accumulated = new StringBuilder();

                    ReActAgent agent = agentFactory.create(DEMO_USER_ID, sessionId);
                    // 复用与同步出口同一套装配 —— 治理、权限、状态存储全都一致。
                    return agent.streamEvents(request.message(),
                            agentFactory.contextFor(DEMO_USER_ID, sessionId))
                            // 复用【同一个】出站过滤纯函数：丢子智能体事件、只取正文增量、无增量时用最终结果兜底。
                            .transform(OutboundFilter::textDeltas)
                            .map(text -> {
                                // ⚠️ 累积与帧一一对应，放在同一个 map 里 ——
                                //    放外面会读到另一个作用域的 StringBuilder（永远为空）。
                                accumulated.append(text);
                                return ServerSentEvent.<Object>builder(new DeltaPayload(text))
                                        .event("delta")
                                        .build();
                            })
                            // 收尾：带完整答复与生效的会话号。
                            // concatWith 而非 concatWithValues —— 需要在收尾时刻读到累积文本。
                            .concatWith(Flux.defer(() -> Flux.just(
                                    ServerSentEvent.<Object>builder(
                                            new DonePayload(sessionId, accumulated.toString()))
                                            .event("done")
                                            .build())));
                })
                .subscribeOn(Schedulers.boundedElastic())
                .onErrorResume(e -> Flux.just(ServerSentEvent.<Object>builder(
                                new ErrorPayload(e.getMessage() == null ? "流式请求失败" : e.getMessage()))
                        .event("error")
                        .build()));
    }

    /**
     * 会话号：与同步出口<b>同一套口径</b> —— 前端传了就沿用，没传就新建。
     *
     * <p>⚠️ 不能写死常量 —— 框架按 {@code (userId, sessionId)} 缓存对话状态，
     * 写死等于让所有访客共用一份历史。</p>
     */
    private String resolveSessionId(String requested) {
        if (requested != null && !requested.isBlank()) {
            return requested.trim();
        }
        return DEMO_USER_ID + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    // ─────────────────────────── 帧协议 ───────────────────────────

    /** 正文增量帧的负载。 */
    public record DeltaPayload(String text) {
    }

    /** 收尾帧的负载。 */
    public record DonePayload(String sessionId, String reply) {
    }

    /** 错误帧的负载。 */
    public record ErrorPayload(String message) {
    }

    /** 请求体 —— 与同步出口同名字段，便于前端复用同一个类型。 */
    public record ChatRequest(String sessionId, String message) {
    }
}
