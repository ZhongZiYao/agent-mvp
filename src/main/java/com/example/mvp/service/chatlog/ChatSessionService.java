package com.example.mvp.service.chatlog;

import com.example.mvp.common.ErrorCode;
import com.example.mvp.concurrency.SessionLock;
import com.example.mvp.concurrency.UserConcurrencyGate;
import com.example.mvp.exception.ClientException;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

/**
 * 会话服务 —— <b>把「存储 + 两个门」串成业务可用的一把</b>。
 *
 * <h3>★ 为什么锁和门要在这里而不是在 Controller</h3>
 * <p>Controller 有两条出口（同步 / SSE），<b>两条都要走同一套并发控制</b>。
 * 「能力只接在一条路上」是本项目反复踩的坑（站 3/站 4/站 6 各踩一次），
 * 所以把锁与门收进 Service，<b>Controller 只管调用</b>。</p>
 *
 * <h3>★ 释放顺序：先门后锁</h3>
 * <p>拿的时候先过「用户并发门」（快速失败，不占会话锁），
 * 再过「会话串行锁」（慢，排队）。
 * <b>释放时必须逆序</b> —— 否则会先放掉锁让别人进来、而门还没放，
 * 造成「短暂超限」。</p>
 */
@Service
public class ChatSessionService {

    private final ChatMessageStore store;
    private final SessionLock sessionLock;
    private final UserConcurrencyGate concurrencyGate;

    public ChatSessionService(ChatMessageStore store,
                              SessionLock sessionLock,
                              UserConcurrencyGate concurrencyGate) {
        this.store = store;
        this.sessionLock = sessionLock;
        this.concurrencyGate = concurrencyGate;
    }

    /**
     * 开启一次「会话内对话」—— <b>拿到两个门的许可</b>。
     *
     * <p><b>⚠️ 调用方必须在 finally 里 {@code lease.close()}</b>，
     * 否则并发槽位会永久泄漏（该用户后续所有请求都被拒）。
     * 这一点在 SSE 路径上尤其重要 —— 流是异步的，方法早就返回了。</p>
     *
     * @param userId    用户标识
     * @param sessionId 会话号
     * @return 租约（用完必须关）
     */
    public Lease open(String userId, String sessionId) {
        // ① 先过并发门：超限直接拒绝（快速失败，不去抢会话锁）
        UserConcurrencyGate.Releasable gate = concurrencyGate.acquire(userId, sessionId);
        SessionLock.Releasable lock = null;
        try {
            // ② 再过会话串行锁：同一会话排队
            lock = sessionLock.acquire(sessionId);
        } catch (RuntimeException e) {
            // ⚠️ 锁没拿到 ⇒ 必须把门放掉，否则槽位泄漏
            gate.release();
            throw e;
        }
        // 释放顺序与获取顺序相反
        final SessionLock.Releasable acquiredLock = lock;
        return new Lease(userId, sessionId, gate, acquiredLock);
    }

    /** 记一条用户消息。 */
    public ChatMessage recordUser(String sessionId, String userId, String content) {
        return store.append(ChatMessage.user(sessionId, userId, content));
    }

    /** 记一条助手消息（<b>正文必须已脱敏</b>）。 */
    public ChatMessage recordAssistant(String sessionId, String userId,
                                       String content, String finishReason) {
        return store.append(ChatMessage.assistant(sessionId, userId, content, finishReason));
    }

    /** 查会话历史（游标翻页）。 */
    public List<ChatMessage> history(String sessionId, Long beforeId, int limit) {
        return store.findBySession(sessionId, beforeId, limit);
    }

    /** 会话消息总数。 */
    public long messageCount(String sessionId) {
        return store.countBySession(sessionId);
    }

    /**
     * ★ 归属校验：这个会话是不是该用户的。
     *
     * <p><b>不这么做就是水平越权</b>：改一下 URL 里的 sessionId 就能读到别人的对话记录。
     * 判定依据是「该会话里有没有这个 userId 的消息」——
     * 空会话（还没发过消息）视为「不属于任何人」，由调用方决定怎么处理。</p>
     */
    public boolean ownsSession(String userId, String sessionId) {
        if (userId == null || sessionId == null) {
            return false;
        }
        // ★ 站 11：从「翻最近 200 条找一找」改成精确判定。
        //   原来那种写法在长会话里会假阴性（自己的消息都在更早处 ⇒ 打不开自己的会话）。
        return store.existsUserMessage(sessionId, userId);
    }

    /**
     * ★ 站 11：解析「本次要写入的会话号」—— <b>同步与 SSE 两条出口共用这一份</b>。
     *
     * <p>改造前两条出口各自有一份 {@code resolveSessionId}，且<b>都不做归属校验</b>：
     * 前端传什么会话号就往什么会话里写。配合 {@link #ownsSession} 的
     * 「会话里有我的消息就算我的」判定，A 往 B 的会话写一条就能读到 B 的全部历史。
     *
     * <h3>规则</h3>
     * <ol>
     *   <li>不传 ⇒ 服务端生成 {@code ${userId}-${uuid8}}（会话号归服务端管，
     *       前端不再自造 {@code web-xxxx}）；</li>
     *   <li>传了但会话号里编码的是<b>别的用户</b>（服务端格式的前缀对不上）⇒ 直接拒；</li>
     *   <li>会话里已有消息且不属于当前用户 ⇒ 拒（<b>不泄露「存在」这件事</b>，
     *       与「会话不存在」返回同一句）；</li>
     *   <li>会话还是空的（还没人说话）⇒ 放行 —— 新会话本来就没人拥有。</li>
     * </ol>
     *
     * @param requested 前端给的会话号，可为空
     * @param userId    已鉴权用户
     * @return 可写入的会话号
     * @throws ClientException 无权写入该会话
     */
    public String resolveWritableSession(String requested, String userId) {
        if (userId == null || userId.isBlank()) {
            throw new ClientException(ErrorCode.UNAUTHORIZED, "未登录或令牌无效");
        }
        if (requested == null || requested.isBlank()) {
            return userId + "-" + UUID.randomUUID().toString().substring(0, 8);
        }
        String sessionId = requested.trim();

        // ① 会话号编码了别的用户（服务端生成的格式是 ${userId}-${uuid8}）⇒ 直接拒。
        //    这一条是纵深防御：即使会话还是空的，也不许把别人的会话号「认领」成自己的。
        if (sessionId.startsWith("u-") && !sessionId.startsWith(userId + "-")) {
            throw new ClientException(ErrorCode.UNAUTHORIZED, "无权访问该会话");
        }
        // ② 已有消息但不是我的 ⇒ 拒
        if (store.countBySession(sessionId) > 0 && !ownsSession(userId, sessionId)) {
            throw new ClientException(ErrorCode.UNAUTHORIZED, "无权访问该会话");
        }
        return sessionId;
    }

    /** 是否还有比 cursor 更早的消息（决定前端「加载更多」按钮显不显示）。 */
    public boolean hasOlderThan(String sessionId, Long cursor) {
        if (cursor == null) {
            return false;
        }
        return !store.findBySession(sessionId, cursor, 1).isEmpty();
    }

    /** 该用户当前在跑的会话数（观测用）。 */
    public int runningSessions(String userId) {
        return concurrencyGate.runningSessions(userId);
    }

    /** 上限。 */
    public int maxConcurrentSessions() {
        return concurrencyGate.maxConcurrent();
    }

    /**
     * 会话租约 —— <b>用完必须关</b>。
     *
     * <p>实现 {@link AutoCloseable} 是为了能用 try-with-resources，
     * 从语法上保证「不会忘记释放」。</p>
     *
     * <p><b>★ 携带 userId / sessionId 的原因</b>：SSE 的 done 回调跑在
     * <b>订阅线程</b>上，那里拿不到 {@code HttpServletRequest}。
     * 把身份放进租约里，回调就能自己落库 —— 不必再依赖线程上下文那种脆弱的传递方式。</p>
     */
    public static final class Lease implements AutoCloseable {

        private final String userId;
        private final String sessionId;
        private final UserConcurrencyGate.Releasable gate;
        private final SessionLock.Releasable lock;
        private boolean closed;

        private Lease(String userId, String sessionId,
                      UserConcurrencyGate.Releasable gate, SessionLock.Releasable lock) {
            this.userId = userId;
            this.sessionId = sessionId;
            this.gate = gate;
            this.lock = lock;
        }

        /** 租约归属的用户。 */
        public String userId() {
            return userId;
        }

        /** 租约归属的会话。 */
        public String sessionId() {
            return sessionId;
        }

        /** 释放（<b>幂等</b>：重复调用不会重复释放）。 */
        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            // 逆序：先锁后门
            try {
                lock.release();
            } finally {
                gate.release();
            }
        }
    }
}
