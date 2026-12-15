package com.example.mvp.service.chatlog;

import com.example.mvp.common.ErrorCode;
import com.example.mvp.config.ChatConfig.ChatProperties;
import com.example.mvp.concurrency.SessionLock;
import com.example.mvp.concurrency.UserConcurrencyGate;
import com.example.mvp.exception.ClientException;
import com.example.mvp.memory.LongTermMemoryLearner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 会话服务 —— <b>把「存储 + 两个门 + 会话归属」串成业务可用的一把</b>。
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
 *
 * <h3>★ 站 11 阶段 B：会话实体接上 {@code cs_session}</h3>
 * <ul>
 *   <li><b>不预创建空会话</b>：会话行在第一条用户消息到达时由
 *       {@link #ensureSession} 创建（参考 ragent）；</li>
 *   <li><b>归属的第一真相是 {@code cs_session.user_id}</b>：只要会话行存在，
 *       归属就以它为准，<b>哪怕一条消息都没有</b>；没有会话行时（存量数据）才回退消息判定；</li>
 *   <li><b>会话列表</b>按 {@code user_id} 过滤 + 最近活跃倒序。</li>
 * </ul>
 */
@Service
public class ChatSessionService {

    private static final Logger log = LoggerFactory.getLogger(ChatSessionService.class);

    private final ChatMessageStore store;
    private final ChatSessionStore sessionStore;
    private final SessionLock sessionLock;
    private final UserConcurrencyGate concurrencyGate;

    /** 标题最大字数（由装配层注入）。 */
    private final int titleMaxLength;

    /**
     * ★ 站 32 阶段二：<b>长期记忆学习器</b>（可选依赖 —— 关闭时为 null）。
     *
     * <p>⚠️ 为什么用 setter 而不是构造参数：本类的构造器被<b>十几处测试</b>直接调用
     * （站 7 已经踩过「改一处、动全身」），而长期记忆是<b>增益型</b>的可选能力
     * —— 没有它时一切照旧。</p>
     */
    private LongTermMemoryLearner memoryLearner;

    public ChatSessionService(ChatMessageStore store,
                              ChatSessionStore sessionStore,
                              SessionLock sessionLock,
                              UserConcurrencyGate concurrencyGate,
                              ChatProperties properties) {
        this.store = store;
        this.sessionStore = sessionStore;
        this.sessionLock = sessionLock;
        this.concurrencyGate = concurrencyGate;
        this.titleMaxLength = properties == null ? 30 : properties.resolvedTitleMaxLength();
    }

    /** ★ 站 32 阶段二：注入长期记忆学习器（可选）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setMemoryLearner(LongTermMemoryLearner memoryLearner) {
        this.memoryLearner = memoryLearner;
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

    // ── 会话实体（阶段 B）────────────────────────────────────────────────

    /**
     * ★ 阶段 B：确保会话存在 —— <b>幂等</b>。
     *
     * <p>会话行在<b>第一条用户消息</b>到达时创建（不预创建空会话）；
     * 已存在则只更新活跃时间。<b>必须在会话锁内调用</b>
     * （两个并发首条消息都发现「会话不存在」时会撞唯一键）。</p>
     *
     * @param sessionId        会话号
     * @param userId           归属用户
     * @param firstUserMessage 首条用户消息（用来生成标题；后续调用可传 null）
     * @return 会话（已落库）
     */
    public ChatSession ensureSession(String sessionId, String userId, String firstUserMessage) {
        if (sessionId == null || sessionId.isBlank() || userId == null || userId.isBlank()) {
            throw new ClientException(ErrorCode.INVALID_PARAM, "会话号或用户标识为空");
        }
        Optional<ChatSession> existing = sessionStore.find(sessionId);
        if (existing.isPresent()) {
            sessionStore.touch(sessionId);
            return existing.get();
        }
        String title = SessionTitleGenerator.truncate(firstUserMessage, titleMaxLength);
        ChatSession created = sessionStore.save(ChatSession.open(sessionId, userId, title));
        log.debug("[session] 新建会话 sessionId={} userId={} title={}", sessionId, userId, title);
        return created;
    }

    /** 该用户的会话列表（最近活跃倒序）。 */
    public List<ChatSession> listConversations(String userId, int limit) {
        return sessionStore.listByUser(userId, limit);
    }

    /**
     * 关闭会话（软删）。
     *
     * @throws ClientException 会话不存在或不属于该用户（<b>两者返回同一句</b>，不泄露「存在」）
     */
    public void closeConversation(String userId, String sessionId) {
        if (userId == null || userId.isBlank() || sessionId == null || sessionId.isBlank()) {
            throw new ClientException(ErrorCode.UNAUTHORIZED, "无权访问该会话");
        }
        if (!sessionStore.close(sessionId, userId)) {
            throw new ClientException(ErrorCode.UNAUTHORIZED, "无权访问该会话");
        }
    }

    /**
     * 记一条用户消息。
     *
     * <p>★ 站 32 阶段二：<b>长期记忆的游标触发点就在这里</b>。
     * 选这里的理由：<b>同步出口与 SSE 出口都走这一个方法</b>
     * ⇒ 能力天然覆盖两条路（这正是「能力不能只接在一条路上」的解法：
     * 挂在<b>两条路的汇合点</b>，而不是各挂一次）。</p>
     *
     * <p>两个动作：</p>
     * <ol>
     *   <li><b>入口建游标</b>（消息落库之前）：游标是「从哪开始学」的界线，
     *       它必须在这条消息落库前就存在，否则第一次学习会拿不到边界；</li>
     *   <li><b>★ 站 32 阶段九：学习触发点挪到【轮次结束】</b>
     *       （见 {@link #recordAssistant}）—— 原来在这里触发会与本轮工具写入赛跑。</li>
     * </ol>
     */
    public ChatMessage recordUser(String sessionId, String userId, String content) {
        if (memoryLearner != null) {
            // ★ 入口建游标：必须在消息落库之前
            memoryLearner.ensureCursor(userId);
        }
        ChatMessage stored = store.append(ChatMessage.user(sessionId, userId, content));
        sessionStore.touch(sessionId);
        return stored;
    }

    /**
     * 记一条助手消息（<b>正文必须已脱敏</b>）。
     *
     * <p>★ 站 32 阶段九：<b>后台学习在这里触发</b>（同步出口与 SSE 出口共用这一个方法）。</p>
     *
     * <p>★ <b>为什么不能挂在「用户消息落库」那一刻</b>（实测踩到）：
     * 那时候本轮还在跑，模型<b>可能还没调</b> {@code remember_memory} 工具
     * ⇒ 后台裁决读到的「已处理消息集合」是旧的 ⇒ 它会把这条消息再抽一遍
     * ⇒ 实测同一件事入库两次（「以后请叫我李工」+「用户希望被称呼为李工」）。
     * ⇒ 挪到<b>轮次结束</b>（助手消息落库 = 本轮工具调用已经结束、写入已经落库）
     * ⇒ 后台裁决一定能看到工具写的记忆 ⇒ 确定性跳过。</p>
     *
     * <p>★ 对齐 ragent：它也是「入口建游标（{@code ensureCursor}）+ 轮次结束后触发学习
     * （{@code scheduleMemoryExtraction}，注释写明「轮次结束后异步尝试一次」）。</p>
     */
    public ChatMessage recordAssistant(String sessionId, String userId,
                                       String content, String finishReason) {
        return recordAssistant(sessionId, userId, content, finishReason, null);
    }

    /**
     * ★ 站 58：落库助手消息（带出处证据）。
     *
     * <p>出处<b>只落 {@code answer_evidence} 列</b>，<b>不进答复正文</b> ——
     * 用户看到的是答案，不是文件路径（口径与 customer_work 一致）。</p>
     *
     * @param answerEvidence 本轮出处证据（JSON）；可为 null
     */
    public ChatMessage recordAssistant(String sessionId, String userId,
                                       String content, String finishReason, String answerEvidence) {
        ChatMessage stored = store.append(
                ChatMessage.assistant(sessionId, userId, content, finishReason, answerEvidence));
        sessionStore.touch(sessionId);
        if (memoryLearner != null) {
            // ★ 异步：学习是后台任务，不在用户的响应路径上
            reactor.core.scheduler.Schedulers.boundedElastic()
                    .schedule(() -> memoryLearner.learn(userId));
        }
        return stored;
    }

    /** 查会话历史（游标翻页）。 */
    public List<ChatMessage> history(String sessionId, Long beforeId, int limit) {
        return store.findBySession(sessionId, beforeId, limit);
    }

    /**
     * 历史的一页（含翻页游标）—— <b>两个历史端点共用这一份组装</b>。
     *
     * @param sessionId 会话号
     * @param beforeId  游标：只取比它更早的；不传取最新一页
     * @param limit     本页条数（不传用默认值；上限 200）
     */
    public HistoryPage historyPage(String sessionId, Long beforeId, Integer limit) {
        int pageSize = limit == null || limit <= 0 ? 20 : Math.min(limit, 200);
        List<ChatMessage> messages = store.findBySession(sessionId, beforeId, pageSize);
        long total = store.countBySession(sessionId);

        // 还有更早的？—— 看本页最小 id 之前是否还有消息
        Long nextCursor = messages.isEmpty() ? null : messages.get(0).id();
        boolean hasMore = nextCursor != null && total > messages.size()
                && hasOlderThan(sessionId, nextCursor);
        return new HistoryPage(sessionId, messages, hasMore, nextCursor);
    }

    /** 会话消息总数。 */
    public long messageCount(String sessionId) {
        return store.countBySession(sessionId);
    }

    /**
     * ★ 归属校验：这个会话是不是该用户的。
     *
     * <p><b>不这么做就是水平越权</b>：改一下 URL 里的 sessionId 就能读到别人的对话记录。</p>
     *
     * <p><b>★ 阶段 B：会话行是第一真相</b> —— 只要 {@code cs_session} 里有行，
     * 归属就以它的 {@code user_id} 为准，<b>哪怕这个会话一条消息都没有</b>；
     * 没有会话行时（存量数据）才回退到「消息里有没有该用户的」这条旧口径。</p>
     */
    public boolean ownsSession(String userId, String sessionId) {
        if (userId == null || sessionId == null) {
            return false;
        }
        Optional<ChatSession> session = sessionStore.find(sessionId);
        if (session.isPresent()) {
            return userId.equals(session.get().userId());
        }
        // 无会话行 ⇒ 回退消息判定（精确 EXISTS，不再翻页找）
        return store.existsUserMessage(sessionId, userId);
    }

    /**
     * ★ 站 11：解析「本次要写入的会话号」—— <b>同步与 SSE 两条出口共用这一份</b>。
     *
     * <p>改造前两条出口各自有一份 {@code resolveSessionId}，且<b>都不做归属校验</b>：
     * 前端传什么会话号就往什么会话里写。配合 {@link #ownsSession} 的
     * 「会话里有我的消息就算我的」判定，A 往 B 的会话写一条就能读到 B 的全部历史。</p>
     *
     * <h3>规则</h3>
     * <ol>
     *   <li>不传 ⇒ 服务端生成 {@code ${userId}-${uuid8}}（会话号归服务端管，
     *       前端不再自造 {@code web-xxxx}）；</li>
     *   <li>传了但会话号里编码的是<b>别的用户</b>（服务端格式的前缀对不上）⇒ 直接拒；</li>
     *   <li>会话<b>有行或有消息</b>且不属于当前用户 ⇒ 拒（<b>不泄露「存在」这件事</b>，
     *       与「会话不存在」返回同一句）；</li>
     *   <li>既无行也无消息 ⇒ 全新会话，放行。</li>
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

        // ① 会话号编码了别人的用户（服务端生成的格式是 ${userId}-${uuid8}）⇒ 直接拒。
        //    这一条是纵深防御：即使会话还是空的，也不许把别人的会话号「认领」成自己的。
        if (sessionId.startsWith("u-") && !sessionId.startsWith(userId + "-")) {
            throw new ClientException(ErrorCode.UNAUTHORIZED, "无权访问该会话");
        }
        // ② 有会话行 或 有消息 ⇒ 必须是自己的
        boolean hasSessionRow = sessionStore.find(sessionId).isPresent();
        if ((hasSessionRow || store.countBySession(sessionId) > 0) && !ownsSession(userId, sessionId)) {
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

    /** 历史的一页（不可变）。 */
    public record HistoryPage(String sessionId, List<ChatMessage> messages,
                              boolean hasMore, Long nextCursor) {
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
