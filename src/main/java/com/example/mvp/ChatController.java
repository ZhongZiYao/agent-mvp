package com.example.mvp;

import com.example.mvp.agent.MvpAgentFactory;
import io.agentscope.core.ReActAgent;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.UUID;

/**
 * HTTP 出入口 —— <b>只有一条路：同步问答</b>。
 *
 * <p><b>这里的每一行都是自建的</b>：框架 core 没有任何「HTTP 端点」「会话」「用户」概念。
 * AgentScope 提供的是 {@link ReActAgent} —— 一个「给它一句话，它回一句话」的对象；
 * 谁来调、调给谁、会话怎么归属，全是接入层的事。
 *
 * <p><b>本 demo 刻意砍掉的东西</b>（都不属于「Agent 心智模型」）：
 * 鉴权、幂等（clientMsgId 去重 / 受理号 / DUPLICATE 回执）、WebSocket 长连接、
 * 会话归属校验。它们是<b>接入层工程</b>，与 Agent 本身怎么工作无关。
 *
 * <p><b>保留的一条纪律</b>：{@code subscribeOn(Schedulers.boundedElastic())}。
 * 见 {@link #chat} 的注释 —— 这是踩过的真坑。
 */
@RestController
public class ChatController {

    /**
     * 演示用固定用户 id。
     *
     * <p>去掉鉴权后不再有「谁在问」的概念。框架内部按 {@code (userId, sessionId)}
     * 落状态槽位，userId 写死不影响多会话隔离 —— 会话隔离由 sessionId 承担。
     */
    static final String DEMO_USER_ID = "demo";

    private final MvpAgentFactory agentFactory;

    public ChatController(MvpAgentFactory agentFactory) {
        this.agentFactory = agentFactory;
    }

    /**
     * 同步问一句。
     *
     * <p><b>这里踩过一个真实的坑，值得记住</b>：第一版写的是
     * {@code agent.call(...).block()}，在 WebFlux 下直接炸：
     * <pre>
     * IllegalStateException: block()/blockFirst()/blockLast() are blocking,
     * which is not supported in thread reactor-http-nio-2
     * </pre>
     * 原因：REST 端点跑在 Netty 的<b>事件循环线程</b>上，Reactor 明令禁止在 event-loop 上阻塞
     * —— 一阻塞整条 IO 线程就卡死，其他请求全部排队。
     *
     * <p><b>正确写法有两层</b>：
     * <ol>
     *   <li>{@code subscribeOn(Schedulers.boundedElastic())} —— 把订阅链整体挪到弹性线程池，
     *       这样模型调用内部若是同步 HTTP，也不会占住 event-loop；</li>
     *   <li>返回值直接用 {@code Mono} 表达，<b>全程不 .block()</b>。</li>
     * </ol>
     *
     * <p>对照 customer_work：那边同样禁止在响应式链路里 {@code .block()}，
     * 需要落盘的写操作会显式切到 {@code boundedElastic}。
     *
     * @param request 请求体；{@code sessionId} 留空则新建一个会话
     */
    @PostMapping("/api/chat")
    public Mono<ChatReply> chat(@RequestBody ChatRequest request) {
        String sessionId = resolveSessionId(request.sessionId());

        return Mono.defer(() -> {
                    // Agent 由装配层统一构建（模型 / 工具 / 状态槽位 / 权限 / 治理链）
                    ReActAgent agent = agentFactory.create(DEMO_USER_ID, sessionId);
                    return agent.call(request.message(), agentFactory.contextFor(DEMO_USER_ID, sessionId));
                })
                .subscribeOn(Schedulers.boundedElastic())
                .map(reply -> new ChatReply(sessionId, reply == null ? "" : reply.getTextContent()))
                .defaultIfEmpty(new ChatReply(sessionId, ""));
    }

    /**
     * 会话号：前端传了就沿用（多轮对话靠它命中同一份短期记忆），没传就新建一个。
     *
     * <p>⚠️ <b>不能写死常量</b> —— 框架按 {@code (userId, sessionId)} 缓存对话状态，
     * 写死等于让所有请求共用一份历史。
     */
    private String resolveSessionId(String requested) {
        if (requested != null && !requested.isBlank()) {
            return requested.trim();
        }
        return DEMO_USER_ID + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    /** 请求体。 */
    public record ChatRequest(String sessionId, String message) {
    }

    /** 响应体。 */
    public record ChatReply(String sessionId, String reply) {
    }
}
