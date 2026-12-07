package com.example.mvp.controller;

import com.example.mvp.agent.MvpAgentFactory;
import com.example.mvp.common.Result;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.message.Msg;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.scheduler.Schedulers;

import java.util.UUID;

/**
 * HTTP 出入口 —— <b>同步问答</b>。
 *
 * <p><b>这里的每一行都是自建的</b>：框架 core 没有任何「HTTP 端点」「会话」「用户」概念。
 * AgentScope 提供的是 {@link ReActAgent} —— 一个「给它一句话，它回一句话」的对象；
 * 谁来调、调给谁、会话怎么归属，全是接入层的事。</p>
 *
 * <h3>★ 站 7：从 WebFlux 换到 Spring MVC 之后，这个类怎么变</h3>
 * <p>WebFlux 版本直接返回 {@code Mono<ChatReply>}，由框架完成「订阅 → 写响应」。
 * MVC 版本<b>没有这个管道</b>，所以必须自己做三件事：</p>
 * <ol>
 *   <li><b>把 Agent 调用挪出 Tomcat 工作线程</b> ——
 *       {@code subscribeOn(Schedulers.boundedElastic())}。
 *       <b>这不是可选项</b>：模型调用可能耗时数十秒，占住工作线程就等于服务不可用。
 *       ⚠️ MVC 下不会像 WebFlux 那样直接抛「block on event-loop」的异常
 *       （Tomcat 线程不是 Reactor 的 event-loop），<b>所以它不会报错，只会静悄悄地拖垮服务</b> ——
 *       <b>这是换栈之后最危险的一处：问题从「立刻炸」变成了「慢慢坏」。</b></li>
 *   <li><b>自己阻塞等待结果</b> —— {@code .block()}。
 *       在 MVC 的工作线程上阻塞是允许的（线程池会换线程），
 *       但前提是第 1 条已经把订阅链挪到了别的线程池。</li>
 *   <li><b>自己组装响应体</b> —— 用 {@link Result} 统一结构。</li>
 * </ol>
 *
 * <p><b>⚠️ 超时必须有</b>：{@code .block(Duration)} 的超时是<b>兜底</b>，
 * 防止模型侧卡死把线程永久占住。没有超时，一个卡住的请求能拖垮整个线程池。</p>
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

    /**
     * 单次问答的等待上限。
     *
     * <p>模型调用 + 工具调用 + 落库的合理上限是 60 秒；超过就当超时。
     * <b>它同时是 Tomcat 工作线程被占住的上限</b> —— 这就是为什么要有它。</p>
     */
    static final java.time.Duration CALL_TIMEOUT = java.time.Duration.ofSeconds(60);

    private final MvpAgentFactory agentFactory;

    public ChatController(MvpAgentFactory agentFactory) {
        this.agentFactory = agentFactory;
    }

    /**
     * 同步问一句。
     *
     * @param request 请求体；{@code sessionId} 留空则新建一个会话
     */
    @PostMapping("/api/chat")
    public Result<ChatReply> chat(@RequestBody ChatRequest request) {
        String sessionId = resolveSessionId(request.sessionId());

        // Agent 由装配层统一构建（模型 / 工具 / 状态槽位 / 权限 / 治理链）
        ReActAgent agent = agentFactory.create(DEMO_USER_ID, sessionId);

        // ⚠️ 顺序很重要：先 subscribeOn（挪出 Tomcat 线程），再 block（在这个线程上等）。
        //    反过来写就是「在 Tomcat 线程上直接跑模型调用」。
        Msg reply = agent.call(request.message(), agentFactory.contextFor(DEMO_USER_ID, sessionId))
                .subscribeOn(Schedulers.boundedElastic())
                .block(CALL_TIMEOUT);

        String text = reply == null ? "" : reply.getTextContent();
        return Result.success(new ChatReply(sessionId, text));
    }

    /**
     * 会话号：前端传了就沿用（多轮对话靠它命中同一份短期记忆），没传就新建一个。
     *
     * <p>⚠️ <b>不能写死常量</b> —— 框架按 {@code (userId, sessionId)} 缓存对话状态，
     * 写死等于让所有请求共用一份历史。</p>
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
