package com.example.mvp.controller;

import com.example.mvp.agent.MvpAgentFactory;
import com.example.mvp.common.Result;
import com.example.mvp.security.AuthInterceptor;
import com.example.mvp.security.CurrentUserContext;
import com.example.mvp.service.chatlog.ChatSessionService;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.message.Msg;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.scheduler.Schedulers;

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
        // ★ 站 11：会话号解析 + 归属校验收在 Service 一处（与 SSE 出口共用）
        String sessionId = chatSessionService.resolveWritableSession(request.sessionId(), userId);

        // ★ 拿两个门：用户并发上限 + 会话串行。try-with-resources 保证一定释放。
        try (ChatSessionService.Lease lease = chatSessionService.open(userId, sessionId)) {
            // ★ 阶段 B：会话行在首条消息时创建（幂等；不预创建空会话）。
            //   必须在会话锁内 —— 两个并发首条消息都会发现「会话不存在」。
            chatSessionService.ensureSession(sessionId, userId, request.message());
            chatSessionService.recordUser(sessionId, userId, request.message());

            ReActAgent agent = agentFactory.create(userId, sessionId);

            // ⚠️ 顺序很重要：先 subscribeOn（挪出 Tomcat 线程），再 block（在这个线程上等）。
            Msg reply = agent.call(request.message(), agentFactory.contextFor(userId, sessionId))
                    .subscribeOn(Schedulers.boundedElastic())
                    // ★★ 站 16：身份【显式】写进 Reactor Context（与 SSE 出口同一套口径）。
                    //   同步出口虽然一直正常，但「正常」依赖的是自动捕获的时序运气；
                    //   显式写一次 ⇒ 两条出口的行为由同一行代码保证，而不是靠时序。
                    .contextWrite(ctx -> ctx.put(CurrentUserContext.CONTEXT_KEY, userId))
                    .block(CALL_TIMEOUT);

            String text = reply == null ? "" : reply.getTextContent();
            // 落库的必须是【脱敏后】的正文 —— 治理链在 Agent 内部，
            // 这里拿到的 reply 已经是脱敏版本。
            // ★ 站 17：结束原因取框架写在消息元数据里的那个（MODEL_STOP / MAX_ITERATIONS / …），
            //   之前一直传 null ⇒ 库里分不清「正常答完」与「轮次用尽」。
            String finishReason = reply == null || reply.getGenerateReason() == null
                    ? "COMPLETED" : reply.getGenerateReason().name();
            chatSessionService.recordAssistant(sessionId, userId, text, finishReason);

            return Result.success(new ChatReply(sessionId, text));
        }
    }

    /** 请求体。 */
    public record ChatRequest(String sessionId, String message) {
    }

    /** 响应体。 */
    public record ChatReply(String sessionId, String reply) {
    }
}
