package com.example.mvp.agent.api;

import com.example.mvp.agent.MvpAgentFactory;
import com.example.mvp.agent.stream.OutboundFilter;
import com.example.mvp.identity.session.ChatTurnRegistry;
import com.example.mvp.identity.security.AuthInterceptor;
import com.example.mvp.core.context.CurrentUserContext;
import com.example.mvp.identity.audit.AuditSink;
import com.example.mvp.agent.memory.LongTermMemoryContextKeys;
import com.example.mvp.identity.session.ChatMessage;
import com.example.mvp.identity.session.ChatSessionService;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentResultEvent;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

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
 * <h3>★ 站 14：<b>「用户实际看到的那份正文」只有一个来源</b></h3>
 * <p>落库、审计、done 帧三处必须用<b>同一份字符串</b>，
 * 否则「审计 == 用户所见」这条承诺就是假的。本类用
 * {@link #canonicalReply} 收敛出这一份：</p>
 * <ul>
 *   <li><b>正常收尾</b>：权威终稿 = 治理链改写后的最终结果事件
 *       （含站 14 的金额接地修正、站 3 的脱敏）；
 *       没有最终结果时退回逐片累积的内容；</li>
 *   <li><b>中途出错</b>（agent 自己失败）：用户已经看到的就是那半截 ⇒ 落库与审计都记这半截，
 *       并用 {@code finish_reason=ERROR} 与 {@code CHAT_REPLY_INTERRUPTED} 标出「没答完」。</li>
 *   <li><b>★ 站 41：客户端断开（刷新 / 关标签页 / 切走）不再算「没答完」</b>——
 *       那一轮照样跑完、照样落库<b>完整正文 + {@code COMPLETED}</b>；
 *       用户刷新回来拉历史就能看到完整答复（实测：旧行为下库里只剩「我这」两个字）。</li>
 * </ul>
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

    /** ★ 站 14：审计动作 —— 正常收尾。 */
    static final String AUDIT_COMPLETED = "CHAT_REPLY";
    /** ★ 站 14：审计动作 —— 中途出错/断开（用户只看到了半截）。 */
    static final String AUDIT_INTERRUPTED = "CHAT_REPLY_INTERRUPTED";

    /** ★ 站 14：空终稿时给用户的一句话（终稿为空 ⇒ 用户什么也没看到）。 */
    static final String EMPTY_REPLY_MESSAGE = "服务暂时不可用，请稍后重试";

    /** ★ 站 32：超时给用户的一句话。 */
    static final String SSE_TIMEOUT_MESSAGE = "响应超时，请重试";

    /** ★ 站 42：续订时这一轮已经不在了（过期 / 不属于该用户）。 */
    static final String TURN_EXPIRED_MESSAGE = "这次回复已经结束，请刷新页面查看";

    private final MvpAgentFactory agentFactory;
    private final ChatSessionService chatSessionService;
    /** ★ 站 14：审计写入方（可查询的留痕）。 */
    private final AuditSink auditSink;
    /** ★ 站 42：turn 事件日志（续订用的底座）。 */
    private final ChatTurnRegistry turnRegistry;

    public ChatStreamController(MvpAgentFactory agentFactory, ChatSessionService chatSessionService,
                                AuditSink auditSink, ChatTurnRegistry turnRegistry) {
        this.agentFactory = agentFactory;
        this.chatSessionService = chatSessionService;
        this.auditSink = auditSink;
        this.turnRegistry = turnRegistry;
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
        // ⚠️ 这是「服务端已经流式返回了，但被代理/容器缓存后再一次性吐给浏览器」的经典坑
        //   （Nginx 部署时的对应物是 proxy_buffering off / proxy_cache off），
        //   在容器层就是这一行 flush。
        // ⚠️ done 只能发一次 —— 防止「正常收尾」与「异常收尾」两条路径都发
        AtomicBoolean finished = new AtomicBoolean(false);
        // ★ 站 32：emitter 的收尾也只允许发生一次。
        //   框架层面二次 complete 本身是安全的（javap -c 实测 Spring 7.0.11：
        //   DeferredResult#setResultInternal 用 isSetOrExpired() 双重检查，二次调用静默 no-op），
        //   但「谁最后收尾」这件事一旦不确定，排查起来很痛苦 ⇒ 结构上杜绝。
        AtomicBoolean completed = new AtomicBoolean(false);

        // ★ 站 11：会话号解析 + 归属校验（与同步出口共用 Service 里那一份）。
        //   失败时把错误帧推给前端，而不是让它干等 —— 与并发超限的处理方式一致。
        String sessionId;
        try {
            sessionId = chatSessionService.resolveWritableSession(request.sessionId(), userId);
        } catch (RuntimeException e) {
            sendErrorDirect(emitter, httpResponse, e, finished, completed);
            return emitter;
        }

        // 累积正文 —— done 帧要带完整答复。
        // ⚠️ 必须是【每次请求一份】的：不能做成字段，否则并发请求会互相污染。
        // ⚠️ 用 StringBuffer 而不是 StringBuilder：累积在 worker 线程上写，
        //    而「客户端断开」那条路径在容器线程上读 ⇒ StringBuilder 并发读写不安全。
        StringBuffer accumulated = new StringBuffer();

        // ★ 站 14：权威终稿 —— 治理链（脱敏 + 金额接地）改写后的最终结果。
        //   没有它，done 帧只能带逐片累积的内容，而流里没有金额修正 ⇒ 用户看到的仍是错数字。
        AtomicReference<String> finalText = new AtomicReference<>();
        // ★ 站 58：本轮答复的【出处证据】—— 只落 answer_evidence 列，不进答复正文
        AtomicReference<String> answerEvidence = new AtomicReference<>();

        // ★ 租约在这里拿，但【不能在方法返回时释放】—— 流还没结束。
        //   释放挂在下面三条收尾路径上（complete / error / 客户端断开）。
        ChatSessionService.Lease lease;
        try {
            lease = chatSessionService.open(userId, sessionId);
        } catch (RuntimeException e) {
            // 并发超限 / 等锁超时 —— 直接把错误推给前端，不让它干等超时
            sendErrorDirect(emitter, httpResponse, e, finished, completed);
            return emitter;
        }

        // ★ 站 42：这一轮 = 一条【只追加的事件日志】（turn）。
        //   首轮连接与后来的「续订」连接都是它的订阅者 ⇒ 同一个 turn 只有一份真相。
        String turnId = turnRegistry.openTurn(userId, sessionId);
        ChatTurnRegistry.Turn turn = turnRegistry.turn(turnId);
        // ★ 先订阅、再产生事件（业界的顺序）：否则第一帧可能在订阅之前就 publish 了。
        turnRegistry.subscribe(turn, emitter, 0L, () -> flush(httpResponse),
                () -> completeOnce(emitter, completed));

        // ★ 客户端主动断开（关页面/切路由）时也要释放租约，
        //   否则槽位泄漏。这是「第四条收尾路径」，最容易漏。
        emitter.onCompletion(() -> {
            // ★ 站 46：连接一断就退订（浏览器一刷新，容器立刻断 ⇒ 立刻退订）
            //   ⇒ 不用等「下一帧推失败才发现」⇒ 狂点刷新时不会刷屏、也不会堆积无效工作
            turnRegistry.detach(turn, emitter);
            lease.close();
        });
        emitter.onTimeout(() -> handleTimeout(turn, turnId, emitter, httpResponse, finished, accumulated,
                sessionId, lease, completed));
        emitter.onError(ex -> {
            log.debug("[sse] client error, sessionId={}: {}", sessionId, ex.getMessage());
            // ★ 站 46：同 onCompletion —— 连接一断就退订
            turnRegistry.detach(turn, emitter);
            // ★ 站 41：客户端断开【不关租约】—— 这一轮还在跑，
            //   它占着的并发槽位与会话锁要等到它真正收尾（sendDone / sendError）才释放。
            //   （提前释放 ⇒ 同一个会话的新请求会和它并发写状态 ⇒ 又是一轮「互相干扰」。）
        });

        try {
            // ★ 阶段 B：会话行在首条消息时创建（幂等；不预创建空会话）。
            //   与同步出口同一处调用 —— 「能力不能只接在一条路上」。
            chatSessionService.ensureSession(sessionId, userId, request.message());
            // ★ 站 32 阶段九：记下【本轮用户消息 id】（与同步出口同一处口径）
            ChatMessage userMessage = chatSessionService.recordUser(sessionId, userId, request.message());

            ReActAgent agent = agentFactory.create(userId, sessionId);
            RuntimeContext runtimeContext = agentFactory.contextFor(userId, sessionId);
            if (userMessage != null && userMessage.messageId() != null) {
                // ★ 用【业务消息号】而不是自增主键：source_message_id 这一列
                //   里后台裁决写的就是业务消息号 ⇒ 两边必须同一口径。
                runtimeContext.put(LongTermMemoryContextKeys.REPLY_TO_MESSAGE_ID, userMessage.messageId());
            }

            // ★ 复用【同一个】出站过滤纯函数 —— 这条链路上不允许出现第二套过滤实现。
            agent.streamEvents(request.message(), runtimeContext)
                    // ★ 站 14：先截获【治理链改写后】的最终结果 —— 它才是权威终稿。
                    //   位置在 transform 之前 ⇒ 看到的是中间件链改写完的事件。
                    .doOnNext(event -> {
                        if (event instanceof AgentResultEvent result && result.getResult() != null) {
                            finalText.set(result.getResult().getTextContent());
                            // ★ 站 58：引用件在处理最终结果时把证据写进了 RuntimeContext ⇒ 这里取走
                            answerEvidence.set(runtimeContext.get(
                                    com.example.mvp.agent.middleware.KnowledgeCitationMiddleware.EVIDENCE_KEY,
                                    String.class));
                        }
                    })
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
                            delta -> send(turn, turnId, sessionId, delta, accumulated),
                            error -> sendError(turn, turnId, emitter, httpResponse, error, finished, sessionId, lease,
                                    accumulated, completed),
                            () -> sendDone(turn, turnId, emitter, httpResponse, accumulated, finished, sessionId, lease,
                                    finalText, answerEvidence, completed));
        } catch (Exception e) {
            // 装配阶段就失败（例如模型没配好）—— 也要把错误送出去并释放租约
            sendError(turn, turnId, emitter, httpResponse, e, finished, sessionId, lease, accumulated, completed);
        }

        return emitter;
    }

    /**
     * ★ 站 43：<b>「我这一轮还在跑吗？」</b> —— 刷新后前端主动问后端。
     *
     * <p>【为什么需要它】会话号与 turn 记账都要等【第一帧】才拿得到 ⇒
     * 模型慢（本地 qwen3:8b 首 token 5~10 秒）时，用户在第一帧到达前刷新页面 ⇒
     * 前端手里没有任何凭据 ⇒ 只能回空页面（实测：等 5~6 秒再刷新就对了）。
     * 而 turn 是<b>请求进来就建好</b>的（早于第一帧）⇒ 这里能立刻回答。</p>
     *
     * <p>⇒ 前端拿到 {@code turnId + sessionId} ⇒ 从头续订（重放全部帧）⇒
     * 用户看到「从头接着打字」（ChatGPT 的行为）。</p>
     *
     * <p>响应：{@code {"turnId":"…","sessionId":"…"}}；没有在跑的那一轮 ⇒ <b>204</b>。</p>
     */
    @GetMapping(value = "/api/chat/turns/active", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, String>> activeTurn(HttpServletRequest httpRequest) {
        String userId = AuthInterceptor.currentUserId(httpRequest);
        ChatTurnRegistry.Turn turn = turnRegistry.activeTurnFor(userId);
        if (turn == null) {
            // ★ 204 = 「没有在跑的」（不是 404：这不是「资源不存在」，而是「当前无此状态」）
            return ResponseEntity.noContent().build();
        }
        return ResponseEntity.ok(Map.of("turnId", turn.turnId(), "sessionId", turn.sessionId()));
    }

    /**
     * ★ 站 42：<b>续订</b> —— 刷新页面后接回【正在进行的同一轮】。
     *
     * <p>业界的标准做法（SSE 规范原生机制）：
     * 客户端带着 {@code Last-Event-ID}（我们用 query 参数 {@code lastEventId}，
     * 因为本项目用 fetch + ReadableStream 而不是 EventSource，带不了自定义头）回来，
     * 服务端<b>先订阅、再重放</b> id 之后的帧 ⇒ 前端接着流式输出。</p>
     *
     * <p>★ 续订<b>不占用</b>并发槽位（那一轮已经在跑，槽位在它收尾时才释放）。</p>
     *
     * @param turnId     那一轮的 turn 号（前端从首帧里拿到）
     * @param lastEventId 客户端已收到的最大 seq（0 = 从头重放）
     */
    @GetMapping(value = "/api/chat/stream/{turnId}", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter resume(@PathVariable String turnId,
                             @RequestParam(value = "lastEventId", defaultValue = "0") long lastEventId,
                             HttpServletRequest httpRequest,
                             HttpServletResponse httpResponse) {
        String userId = AuthInterceptor.currentUserId(httpRequest);
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MILLIS);
        AtomicBoolean completed = new AtomicBoolean(false);
        ChatTurnRegistry.Turn turn = turnRegistry.turn(turnId);
        if (turn == null || !userId.equals(turn.userId())) {
            // ★ 业界的规矩：<b>不要用 5xx</b> —— EventSource 遇到非 200 会【永久停止重连】。
            //   ⇒ 回一个 error 帧，让前端知道「这轮已经没了，重新拉历史」。
            log.info("[sse] 续订失败（turn 不存在或不属于该用户）turnId={} userId={}", turnId, userId);
            try {
                emitter.send(SseEmitter.event()
                        .name(SseFrame.EVENT_ERROR)
                        .data(new SseFrame.ErrorPayload(TURN_EXPIRED_MESSAGE)));
                flush(httpResponse);
            } catch (IOException | IllegalStateException ignored) {
                // 连接已经没了
            }
            completeOnce(emitter, completed);
            return emitter;
        }
        log.info("[sse] 续订 turnId={} lastEventId={} 已产生帧数={}",
                turnId, lastEventId, turn.frameCount());
        turnRegistry.subscribe(turn, emitter, lastEventId, () -> flush(httpResponse),
                () -> completeOnce(emitter, completed));
        return emitter;
    }

    /**
     * ★ 站 32：<b>超时收尾</b>。
     *
     * <p><b>为什么这条路径以前是残缺的</b>：原来的 {@code onTimeout} 回调只有
     * {@code lease.close(); emitter.complete();} —— <b>一个帧都不发</b>。
     * 而前端只在收到 {@code done} / {@code error} 帧时才改气泡状态
     * （{@code mvp-web/src/store/chat.ts}）⇒
     * 超时后客户端收到的是一个「<b>既没有 done 帧、也没有 error 帧的正常 EOF</b>」
     * ⇒ <b>气泡永远停在「正在输入」，用户看不到任何提示</b>。
     * 而且这轮「没答完」也<b>没有落库</b> ⇒ 复盘时看不出中断。</p>
     *
     * <p><b>⚠️ 当前配置下这条路径不会触发</b>（{@code SSE_TIMEOUT_MILLIS = 0} = 不超时，
     * 因为「Agent 推理时长不可预估」）。但它是「一旦有人把超时改成非 0 就会炸」的那种残缺
     * ⇒ 这里补齐，让它<b>配得上那个开关</b>。</p>
     */
    void handleTimeout(ChatTurnRegistry.Turn turn, String turnId,
                       SseEmitter emitter, HttpServletResponse httpResponse, AtomicBoolean finished,
                       StringBuffer accumulated, String sessionId,
                       ChatSessionService.Lease lease, AtomicBoolean completed) {
        log.warn("[sse] timeout, sessionId={}", sessionId);
        // ★ 与站 14 的 sendError 同一口径：HTTP 200 之后不能靠状态码报错，
        //   错误必须走流内事件 ⇒ 这里补一个 error 帧。
        if (finished.compareAndSet(false, true)) {
            // ★ 站 42：进事件日志 ⇒ 续订的连接也能知道「超时了」
            turnRegistry.publish(turn, SseFrame.EVENT_ERROR,
                    new SseFrame.ErrorPayload(SSE_TIMEOUT_MESSAGE));
            // ★ 收尾责任只在 registry 一处
            turnRegistry.completeTurn(turnId, "");
            // ★ 已出网的那半截照常落库 + 审计：这轮确实没答完（站 14 的口径）。
            persistAndAudit(lease, accumulated == null ? "" : accumulated.toString(),
                    FINISH_ERROR, AUDIT_INTERRUPTED);
        }
        if (lease != null) {
            lease.close();
        }
    }

    /**
     * ★ 站 32：emitter 的收尾<b>只允许发生一次</b>。
     *
     * <p>框架层面二次 {@code complete()} 本身是安全的
     * （javap -c 实测 Spring 7.0.11：{@code DeferredResult#setResultInternal}
     * 用 {@code isSetOrExpired()} 双重检查，二次调用静默 no-op，不抛异常也不重复触发回调），
     * 但「谁最后收尾」这件事一旦不确定，排查起来很痛苦 ⇒ <b>结构上杜绝</b>。</p>
     */
    private static void completeOnce(SseEmitter emitter, AtomicBoolean completed) {
        if (completed.compareAndSet(false, true)) {
            emitter.complete();
        }
    }

    /**
     * ★ 站 42：把一段正文<b>追加到这一轮的事件日志</b>（并推给所有订阅者）。
     *
     * <p>【为什么不再直接往 emitter 写】首轮连接与后来的「续订」连接都是 turn 的订阅者
     * ⇒ 只有一个写入口 ⇒ 续订者拿到的帧与首轮<b>完全一致</b>（含 id 与顺序）。</p>
     *
     * <p>★ 累积放在 publish <b>之前</b>：这一轮「产出了什么」与「客户端有没有收到」
     * 是两件事（站 41：客户端断开不再掐断这一轮 ⇒ 落库要记的是这一轮的实际产出）。</p>
     */
    private void send(ChatTurnRegistry.Turn turn, String turnId, String sessionId, String delta,
                      StringBuffer accumulated) {
        if (delta == null || delta.isEmpty()) {
            return;
        }
        accumulated.append(delta);
        turnRegistry.publish(turn, SseFrame.EVENT_DELTA,
                new SseFrame.DeltaPayload(delta, sessionId, turnId));
    }

    /**
     * ★ 站 41：<b>这一轮该怎么记账</b>。
     *
     * <p>【口径变化】客户端断开（用户刷新 / 关标签页 / 切走）<b>不再</b>意味着「没答完」——
     * agent 该跑完还是跑完，答复该落库还是落库。
     * 只有两种情况算「没答完」：</p>
     * <ol>
     *   <li>agent 自己出错（工具炸了 / 上游断了）；</li>
     *   <li>终稿是空的（框架没给出任何正文）。</li>
     * </ol>
     *
     * @param agentFailed 这一轮是不是【执行失败】（不是「客户端走了」）
     * @param reply       权威终稿
     * @return {@code finish_reason}
     */
    static String finishReasonOf(boolean agentFailed, String reply) {
        if (agentFailed) {
            return FINISH_ERROR;
        }
        return (reply == null || reply.isBlank()) ? FINISH_ERROR : FINISH_COMPLETED;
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

    /**
     * ★ 站 14：<b>权威终稿</b> —— 「用户实际看到的那份正文」的唯一来源。
     *
     * <p>优先用治理链改写后的最终结果（脱敏 + 金额接地修正都在里面）；
     * 没有最终结果（模型没给最终答复、或流在结果之前就断了）时，
     * 退回逐片累积的内容 —— 那正是用户看到的。</p>
     */
    public static String canonicalReply(String finalText, String accumulated) {
        if (finalText != null && !finalText.isBlank()) {
            return finalText;
        }
        return accumulated == null ? "" : accumulated;
    }

    /** 收尾帧：带完整答复与生效的会话号。 */
    private void sendDone(ChatTurnRegistry.Turn turn, String turnId,
                          SseEmitter emitter, HttpServletResponse httpResponse,
                          StringBuffer accumulated,
                          AtomicBoolean finished, String sessionId,
                          ChatSessionService.Lease lease,
                          AtomicReference<String> finalText,
                          AtomicReference<String> answerEvidence, AtomicBoolean completed) {
        if (!finished.compareAndSet(false, true)) {
            return;
        }
        String reply = canonicalReply(finalText == null ? null : finalText.get(), accumulated.toString());
        // ★ 站 14：【空终稿 = 没答完】。
        //   实测（8094，本地假模型掐断上游 SSE）：上游半截断流时，
        //   OpenAI 兼容客户端只是打一行「Failed to parse SSE data」就把它当流结束，
        //   框架于是「正常收尾」出一个【空答复】——
        //   ⚠️ 这种情况下审计与消息表里看不出「这轮没答完」，
        //   合规复盘时会把空轮当成「用户问完我们答了空」。
        //   ⇒ 规则：**正常收尾必须有内容**。空终稿一律记成「没答完」。
        // ★ 站 41：判定只看【agent 是不是真的失败】与【终稿有没有内容】——
        //   「客户端断开」不再是「没答完」的理由（这一轮照样跑完、照样落库完整正文）。
        boolean answered = !reply.isBlank();
        // 落库 + 审计：detail 必须是【这一轮实际产出的那份正文】。
        // ★ userId 从租约里取 —— 回调跑在订阅线程上，拿不到 HttpServletRequest。
        // ★ 站 17：finish_reason 记「正常收尾」—— 之前一直传 null，
        //   结果库里分不清「正常答完」与「中途断了」。
        persistAndAudit(lease, reply,
                finishReasonOf(false, reply),
                answered ? AUDIT_COMPLETED : AUDIT_INTERRUPTED,
                answerEvidence == null ? null : answerEvidence.get());
        // ★ 站 42：done 帧进事件日志 ⇒ 【续订的连接也会收到它】（前端据此结束这一轮）
        turnRegistry.publish(turn, SseFrame.EVENT_DONE, new SseFrame.DonePayload(sessionId, reply));
        // 空终稿 ⇒ 补一个错误帧：否则气泡是空的，用户什么都看不到。
        // （错误已经在流内报了 ⇒ HTTP 状态码保持 200，这是 SSE 的正确姿势。）
        if (!answered) {
            turnRegistry.publish(turn, SseFrame.EVENT_ERROR,
                    new SseFrame.ErrorPayload(EMPTY_REPLY_MESSAGE));
        }
        // ★ 这一轮落定 ⇒ 收掉所有还挂着的连接（首轮的 + 续订的）
        //   ★ 收尾责任【只在 registry 一处】—— 它是唯一知道「谁订阅了这一轮」的地方；
        //     controller 再 complete 一次就会重复（Spring 允许，但那是脏的）。
        turnRegistry.completeTurn(turnId, reply);
        // ★ 释放租约（onCompletion 也会调，close 幂等）
        //   ★ 站 41：这里才是释放的【正确时机】—— 这一轮真的收尾了。
        if (lease != null) {
            lease.close();
        }
    }

    /**
     * 错误帧。
     *
     * <p><b>★ 站 17：出错时也要把【用户已经看到的那半截】落库</b>——
     * 否则库里没有这次对话的任何痕迹，回看与审计都缺一段。
     * 已出网的字节无法撤回（这是流式的固有性质），
     * 所以能做的只有：<b>如实留痕 + 标记结束原因</b>，
     * 让「这轮没答完」这件事在数据上可见。</p>
     *
     * <p>★ <b>站 41：这条路径是「agent 自己失败」</b>（工具炸了 / 上游断了），
     * 与「客户端断开」是两回事 —— 客户端断开不走这里（那一轮照常跑完、照常落库）。</p>
     */
    private void sendError(ChatTurnRegistry.Turn turn, String turnId,
                           SseEmitter emitter, HttpServletResponse httpResponse, Throwable error,
                           AtomicBoolean finished, String sessionId, ChatSessionService.Lease lease,
                           StringBuffer accumulated, AtomicBoolean completed) {
        log.error("[sse] stream failed, sessionId={}", sessionId, error);
        if (!finished.compareAndSet(false, true)) {
            return;
        }
        // ★ 已出网的部分落库（finish_reason=ERROR ⇒ 「这轮中途断了」）
        //   审计动作标 INTERRUPTED ⇒ 审计能区分「答完了」与「没答完」。
        persistAndAudit(lease, accumulated == null ? "" : accumulated.toString(),
                FINISH_ERROR, AUDIT_INTERRUPTED);
        // ★ 站 42：error 帧也进事件日志 ⇒ 续订的连接同样知道「这一轮出错了」
        turnRegistry.publish(turn, SseFrame.EVENT_ERROR,
                new SseFrame.ErrorPayload(userFacingMessage(error)));
        // ★ 收尾责任只在 registry 一处（见 sendDone 的同款说明）
        turnRegistry.completeTurn(turnId, "");
        // ⚠️ 站 14：这里用 complete() 而不是 completeWithError(error)。
        //   原因：错误【已经在流内报过了】（error 帧），HTTP 响应早已是 200 且已提交 ——
        //   再让 MVC 的异步错误分发去渲染响应体，只会出现
        //   「No converter for LinkedHashMap with preset Content-Type 'text/event-stream'」
        //   这种「响应已提交还试图写 body」的噪声（实测 8093）。
        //   这正是业界那条共识：**HTTP 200 之后不能靠状态码报错，错误必须走流内事件**。
        if (lease != null) {
            lease.close();
        }
    }

    /**
     * ★ 站 42：<b>还没有 turn</b> 时的错误帧（并发超限 / 等锁超时 / 会话号非法）。
     *
     * <p>这几条路径发生在 turn 创建之前 ⇒ 只能直接往这条连接写。</p>
     */
    private void sendErrorDirect(SseEmitter emitter, HttpServletResponse httpResponse, Throwable error,
                                 AtomicBoolean finished, AtomicBoolean completed) {
        log.error("[sse] request rejected: {}", error.getMessage());
        if (!finished.compareAndSet(false, true)) {
            return;
        }
        try {
            emitter.send(SseEmitter.event()
                    .name(SseFrame.EVENT_ERROR)
                    .data(new SseFrame.ErrorPayload(userFacingMessage(error))));
            flush(httpResponse);
        } catch (IOException | IllegalStateException e) {
            log.debug("[sse] send error failed: {}", e.getMessage());
        } finally {
            completeOnce(emitter, completed);
        }
    }

    /**
     * ★ 站 14：<b>落库 + 审计</b>（两条出口同一口径）。
     *
     * <p><b>⚠️ 两个 try 是分开的</b>：消息落库失败（表结构变了、连接断了…）
     * <b>不许</b>把审计一起吃掉 —— 审计是合规留痕，比消息体更重要。
     * 反过来也一样：审计写失败不许打断对话（用户已经拿到答复了）。</p>
     *
     * @param content    用户实际看到的那份正文（脱敏后）
     * @param finishReason 结束原因（COMPLETED / ERROR）
     * @param auditAction   审计动作（CHAT_REPLY / CHAT_REPLY_INTERRUPTED）
     */
    private void persistAndAudit(ChatSessionService.Lease lease, String content,
                                 String finishReason, String auditAction) {
        persistAndAudit(lease, content, finishReason, auditAction, null);
    }

    /**
     * ★ 站 58：落库 + 审计（带出处证据）。
     *
     * <p>证据只进 {@code cs_message.answer_evidence} 列，<b>不进正文</b>。</p>
     */
    private void persistAndAudit(ChatSessionService.Lease lease, String content,
                                 String finishReason, String auditAction, String answerEvidence) {
        if (lease == null) {
            return;
        }
        try {
            // ★ 站 14：<b>带着身份写</b> —— 回调跑在 worker 线程上，
            //   那里没有身份上下文（ThreadLocal 不跟过去），
            //   而 DAO 层的用户范围拦截器是 fail-closed 的 ⇒ 不带身份就抛异常。
            //   【实测 8094】不这么做时 cs_message 的助手行写得进去（它显式带 user_id），
            //   但 cs_session 的 touch 更新直接失败（它靠拦截器补 user_id），
            //   日志里刷出「当前线程没有用户身份上下文」的告警。
            CurrentUserContext.callWith(lease.userId(), () -> {
                chatSessionService.recordAssistant(lease.sessionId(), lease.userId(), content,
                        finishReason, answerEvidence);
                return null;
            });
        } catch (RuntimeException e) {
            log.warn("[sse] 落库失败 sessionId={}: {}", lease.sessionId(), e.getMessage());
        }
        try {
            auditSink.record(lease.userId(), lease.sessionId(), auditAction, content);
        } catch (RuntimeException e) {
            log.warn("[audit] 写入失败 sessionId={}: {}", lease.sessionId(), e.getMessage());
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
        // ⚠️ 站 14：也要看【异常类名】——
        //   实测撞到过一次：框架的重试耗尽异常，getMessage() 只有一句
        //   「Retries exhausted: 4/4」，看不出是技术细节，但用户一样看不懂。
        String type = error.getClass() == null ? "" : error.getClass().getName();
        boolean technical = raw.contains("HTTP") || raw.contains("{\"")
                || raw.contains("http://") || raw.contains("https://")
                || raw.contains("Exception") || raw.contains("at io.")
                || raw.contains("at java.") || raw.contains("Response body")
                || raw.contains("Retries exhausted")
                || type.startsWith("io.agentscope");
        return technical ? "服务暂时不可用，请稍后重试" : raw;
    }

    /** 请求体 —— 与同步出口同名字段，便于前端复用同一个类型。 */
    public record ChatRequest(String sessionId, String message) {
    }
}
