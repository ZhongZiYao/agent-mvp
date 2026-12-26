package com.example.mvp.agent.api;

import com.example.mvp.agent.MvpAgentFactory;
import com.example.mvp.core.common.Result;
import com.example.mvp.identity.security.AuthInterceptor;
import com.example.mvp.identity.audit.AuditSink;
import com.example.mvp.core.context.CurrentUserContext;
import com.example.mvp.agent.memory.LongTermMemoryContextKeys;
import com.example.mvp.identity.session.ChatMessage;
import com.example.mvp.identity.session.ChatSessionService;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.Msg;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
 *
 * <h3>★ 站 14：审计留痕</h3>
 * <p>审计的 detail 必须是<b>【用户实际看到的那份正文】</b> ——
 * 也就是本方法返回给前端的那份 {@code text}（治理链改写后的最终答复：
 * 已脱敏、金额已接地修正）。<b>落库与审计用同一份字符串</b>，
 * 三者（用户所见 / 消息表 / 审计表）才可能逐字节一致。</p>
 */
@RestController
public class ChatController {

    private static final Logger log = LoggerFactory.getLogger(ChatController.class);

    /** 无鉴权 demo 形态的兜底用户（数据库没启用时拦截器会放行并挂这个）。 */
    static final String DEMO_USER_ID = "demo";

    /**
     * 单次问答的等待上限（秒）。
     *
     * <p><b>它同时是 Tomcat 工作线程被占住的上限</b> —— 没有超时，
     * 一个卡住的请求能拖垮整个线程池。</p>
     */
    static final java.time.Duration CALL_TIMEOUT = java.time.Duration.ofSeconds(60);

    /** ★ 站 14：审计动作 —— 正常收尾。 */
    static final String AUDIT_COMPLETED = "CHAT_REPLY";
    /** ★ 站 14：审计动作 —— 没答完（终稿为空 / 中途出错）。 */
    static final String AUDIT_INTERRUPTED = "CHAT_REPLY_INTERRUPTED";

    private final MvpAgentFactory agentFactory;
    private final ChatSessionService chatSessionService;
    /** ★ 站 14：审计写入方（可查询的留痕）。 */
    private final AuditSink auditSink;

    public ChatController(MvpAgentFactory agentFactory, ChatSessionService chatSessionService,
                          AuditSink auditSink) {
        this.agentFactory = agentFactory;
        this.chatSessionService = chatSessionService;
        this.auditSink = auditSink;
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
            // ★ 站 32 阶段九：记下【本轮用户消息 id】——
            //   长期记忆有两条写入路径（工具当场写 / 后台裁决写），它们都会处理这条消息
            //   ⇒ 必须让两边都认得「这条消息是我」⇒ 靠这个 id（对齐参考实现的 REPLY_TO_MESSAGE_ID）。
            ChatMessage userMessage = chatSessionService.recordUser(sessionId, userId, request.message());

            ReActAgent agent = agentFactory.create(userId, sessionId);
            RuntimeContext runtimeContext = agentFactory.contextFor(userId, sessionId);
            if (userMessage != null && userMessage.messageId() != null) {
                // ★ 用【业务消息号】而不是自增主键：source_message_id 这一列
                //   里后台裁决写的就是业务消息号 ⇒ 两边必须同一口径。
                runtimeContext.put(LongTermMemoryContextKeys.REPLY_TO_MESSAGE_ID, userMessage.messageId());
            }

            // ⚠️ 顺序很重要：先 subscribeOn（挪出 Tomcat 线程），再 block（在这个线程上等）。
            Msg reply = agent.call(request.message(), runtimeContext)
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
            // ★ 站 14：空终稿 = 没答完（上游半截断流时框架会「正常收尾」出一个空答复）
            //   ⇒ 一律记成 ERROR / INTERRUPTED，别让审计里出现「答了空」的轮次。
            boolean answered = !text.isBlank();
            String finishReason = answered
                    ? (reply == null || reply.getGenerateReason() == null
                        ? "COMPLETED" : reply.getGenerateReason().name())
                    : "ERROR";

            // ⚠️ 落库与审计是两个 try：消息落库失败不许把审计一起吃掉
            //   （审计是合规留痕，比消息体更重要）；审计失败也不许打断对话
            //   （用户已经拿到答复了，不能因为留痕失败而报错）。
            // ★ 站 58：出处证据只落库，不进答复正文（用户看到的是答案，不是文件路径）
            String answerEvidence = runtimeContext.get(
                    com.example.mvp.agent.middleware.KnowledgeCitationMiddleware.EVIDENCE_KEY, String.class);
            try {
                chatSessionService.recordAssistant(sessionId, userId, text, finishReason, answerEvidence);
            } catch (RuntimeException e) {
                log.warn("[chat] 落库失败 sessionId={}: {}", sessionId, e.getMessage());
            }
            try {
                auditSink.record(userId, sessionId,
                        answered ? AUDIT_COMPLETED : AUDIT_INTERRUPTED, text);
            } catch (RuntimeException e) {
                log.warn("[audit] 写入失败 sessionId={}: {}", sessionId, e.getMessage());
            }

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
