package com.example.mvp.controller;

import com.example.mvp.agent.MvpAgentFactory;
import com.example.mvp.common.Result;
import com.example.mvp.security.AuthInterceptor;
import com.example.mvp.service.chatlog.ChatSessionService;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.message.Msg;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.scheduler.Schedulers;

import java.util.UUID;

/**
 * HTTP 出入口 —— <b>同步问答</b>。
 *
 * <h3>★ 站 9：这一层加了三件事</h3>
 * <ol>
 *   <li><b>userId 从 JWT 来</b>（{@link AuthInterceptor#currentUserId}），
 *       不再是硬编码的 {@code "demo"} —— 改造前所有访客共用同一个身份槽位；</li>
 *   <li><b>消息落库</b>：用户消息与助手消息都进 {@code cs_message}；</li>
 *   <li><b>并发控制</b>：{@link ChatSessionService#open} 同时拿到
 *       「用户并发门」与「会话串行锁」—— <b>两条出口（同步/SSE）走同一套</b>，
 *       这正是「能力不能只接在一条路上」这条纪律的落点。</li>
 * </ol>
 *
 * <p><b>⚠️ Agent 调用必须离开 Tomcat 工作线程</b>：
 * {@code subscribeOn(Schedulers.boundedElastic())}。
 * MVC 下 {@code .block()} 不会报错，只会<b>静默占住线程</b> ——
 * 模型调用耗时数十秒，攒够线程池就全面不可用（站 7 已定论）。</p>
 */
@RestController
public class ChatController {

    /** 无鉴权 demo 形态的兜底用户（数据库没启用时拦截器会放行并挂这个）。 */
    static final String DEMO_USER_ID = "demo";

    /**
     * 单次问答的等待上限（秒）。
     *
     * <p><b>它同时是 Tomcat 工作线程被占住的上限</b> —— 没有超时，
     * 一个卡住的请求能拖垮整个线程池。</p>
     */
    static final java.time.Duration CALL_TIMEOUT = java.time.Duration.ofSeconds(60);

    private final MvpAgentFactory agentFactory;
    private final ChatSessionService chatSessionService;

    public ChatController(MvpAgentFactory agentFactory, ChatSessionService chatSessionService) {
        this.agentFactory = agentFactory;
        this.chatSessionService = chatSessionService;
    }

    /**
     * 同步问一句。
     *
     * @param request 请求体；{@code sessionId} 留空则新建一个会话
     */
    @PostMapping("/api/chat")
    public Result<ChatReply> chat(@RequestBody ChatRequest request,
                                  HttpServletRequest httpRequest) {
        String userId = AuthInterceptor.currentUserId(httpRequest);
        String sessionId = resolveSessionId(request.sessionId(), userId);

        // ★ 拿两个门：用户并发上限 + 会话串行。try-with-resources 保证一定释放。
        try (ChatSessionService.Lease lease = chatSessionService.open(userId, sessionId)) {
            chatSessionService.recordUser(sessionId, userId, request.message());

            ReActAgent agent = agentFactory.create(userId, sessionId);

            // ⚠️ 顺序很重要：先 subscribeOn（挪出 Tomcat 线程），再 block（在这个线程上等）。
            Msg reply = agent.call(request.message(), agentFactory.contextFor(userId, sessionId))
                    .subscribeOn(Schedulers.boundedElastic())
                    .block(CALL_TIMEOUT);

            String text = reply == null ? "" : reply.getTextContent();
            // 落库的必须是【脱敏后】的正文 —— 治理链在 Agent 内部，
            // 这里拿到的 reply 已经是脱敏版本。
            chatSessionService.recordAssistant(sessionId, userId, text, null);

            return Result.success(new ChatReply(sessionId, text));
        }
    }

    /**
     * 会话号：前端传了就沿用（多轮对话靠它命中同一份短期记忆），没传就新建一个。
     *
     * <p>⚠️ <b>不能写死常量</b> —— 框架按 {@code (userId, sessionId)} 缓存对话状态，
     * 写死等于让所有请求共用一份历史。</p>
     */
    private String resolveSessionId(String requested, String userId) {
        if (requested != null && !requested.isBlank()) {
            return requested.trim();
        }
        return userId + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    /** 请求体。 */
    public record ChatRequest(String sessionId, String message) {
    }

    /** 响应体。 */
    public record ChatReply(String sessionId, String reply) {
    }
}
