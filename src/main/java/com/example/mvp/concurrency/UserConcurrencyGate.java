package com.example.mvp.concurrency;

import com.example.mvp.common.ErrorCode;
import com.example.mvp.exception.ClientException;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 单用户并发门 —— <b>一个用户最多 N 个会话同时在跑</b>。
 *
 * <h3>★ 这是本项目的新需求，不是照抄 customer_work</h3>
 * <p>customer_work 只有「单会话串行锁」（同一 sessionId 的请求排队），
 * <b>没有「单用户跨会话的并发上限」</b>（全量搜索 {@code maxSession} /
 * {@code sessionLimit} / {@code maxConcurrent} 零命中）。
 * 两者解决的是不同问题：</p>
 * <table border="1">
 *   <caption>两个门的区别</caption>
 *   <tr><th></th><th>{@link SessionLock}</th><th>本类</th></tr>
 *   <tr><td>管什么</td><td>同一会话的并发请求</td><td>同一用户的并发会话数</td></tr>
 *   <tr><td>目的</td><td>防止状态被并发写坏</td><td>控制模型调用额度</td></tr>
 *   <tr><td>超限行为</td><td>排队等</td><td><b>直接拒绝</b></td></tr>
 * </table>
 *
 * <h3>「会话在跑」的判定</h3>
 * <p>以 <b>sessionId 为粒度</b>计数：同一会话的多次请求<b>只算一个</b>
 * （重入不重复计数），不同会话各算一个。
 * 这样「一个会话里连续发两条」不会被误判成两个并发。</p>
 *
 * <p>★ <b>站 40：上限改成 1</b>（用户需求：同时只允许一个对话在跑）。
 * 原因：实测里多个对话并发会互相干扰（回复被截断/串台），
 * 而真实场景用户只开一个会话 ⇒ 与其让它们抢同一份状态，不如后来的直接被拒。</p>
 *
 * <p>★ <b>站 40 的第二个修正</b>：首条消息的会话号由服务端生成
 * （见 {@code ChatSessionService#resolveWritableSession}），正常路径下不会是 {@code null}；
 * 但若有人绕过那一步直接传 {@code null}，旧写法会用 {@code sessions.contains(null)}
 * 把<b>第二个并发请求当成「同会话重入」放行</b> ⇒ 上限形同虚设。
 * ⇒ {@code null} 会话号一律换成「本次请求独占」的占位 key（见 {@link #acquire}）。</p>
 *
 * <h3>★★ 为什么必须做引用计数回收</h3>
 * <p>这里踩的是 customer_work 注释里写的同一个坑：
 * 「每见一个新 userId 就往 Map 里放一个条目且永不移除，长期运行会累积成内存泄漏」。
 * <b>归零即摘除</b>，且用 {@code compute} 保证原子性。</p>
 *
 * <h3>⚠️ 进程内实现的边界</h3>
 * <p>本实现是<b>单实例</b>的。多实例部署时每个进程各算各的，
 * 真实上限会变成 {@code N × 实例数}。
 * <b>要跨实例限流得用 Redis</b>（{@code INCR} + 过期，或 Lua 脚本）——
 * 与 {@code SessionLock} 一样，这里先做进程内版，接口留好。</p>
 */
public class UserConcurrencyGate {

    private final Map<String, UserEntry> gates = new ConcurrentHashMap<>();

    /** 单用户最多几个会话同时在跑。 */
    private final int maxConcurrent;

    public UserConcurrencyGate(int maxConcurrent) {
        this.maxConcurrent = maxConcurrent <= 0 ? Integer.MAX_VALUE : maxConcurrent;
    }

    /**
     * 申请一个并发槽位。
     *
     * @param userId    用户标识
     * @param sessionId 会话号
     * @return 释放器（<b>必须在 finally 里调用</b>）
     * @throws ClientException 该用户并发会话数已达上限
     */
    public Releasable acquire(String userId, String sessionId) {
        UserEntry entry = gates.compute(userId, (k, existing) -> {
            UserEntry e = existing == null ? new UserEntry() : existing;
            e.requests++;                    // ★ 引用计数：归零才摘除
            return e;
        });

        // ★ 站 40：占位用的 key。
        //   【为什么不能直接用 sessionId】首条消息的会话号由服务端生成（见 resolveWritableSession），
        //   正常路径下它不会是 null；但万一有人绕过那一步直接传 null，
        //   `sessions.contains(null)` 会让**第二个并发请求被当成「同会话重入」放行**
        //   ⇒ 上限形同虚设（并发全放进来互相干扰）。
        //   ⇒ null 一律换成「本次请求独占」的占位 key：每个并发首条消息各占一格。
        final String slot = sessionId != null ? sessionId : ("new:" + UUID.randomUUID());

        synchronized (entry) {
            // 重入：同一会话已在跑 ⇒ 不重复计数，直接放行
            if (sessionId != null && entry.sessions.contains(sessionId)) {
                entry.requests--;            // 本次不占新槽位
                return () -> { /* 无需释放：槽位是会话占的，不是这次请求占的 */ };
            }
            if (entry.sessions.size() >= maxConcurrent) {
                releaseEntry(userId);
                throw new ClientException(ErrorCode.CONCURRENCY_LIMIT,
                        maxConcurrent <= 1
                                ? "已有一个会话正在进行中，请等它回复完再发起新的会话"
                                : "同时进行的会话已达上限（" + maxConcurrent + " 个），请等待其中一个完成或新建会话");
            }
            entry.sessions.add(slot);
        }

        return () -> {
            synchronized (entry) {
                entry.sessions.remove(slot);
            }
            releaseEntry(userId);
        };
    }

    /** 引用计数减一，归零即摘除条目。 */
    private void releaseEntry(String userId) {
        gates.compute(userId, (k, existing) -> {
            if (existing == null) {
                return null;
            }
            existing.requests--;
            return existing.requests <= 0 ? null : existing;
        });
    }

    /** 该用户当前在跑的会话数（测试与观测用）。 */
    public int runningSessions(String userId) {
        UserEntry entry = gates.get(userId);
        if (entry == null) {
            return 0;
        }
        synchronized (entry) {
            return entry.sessions.size();
        }
    }

    /** 当前跟踪的用户数（测试用：验证条目确实被回收）。 */
    public int trackedUsers() {
        return gates.size();
    }

    /** 上限。 */
    public int maxConcurrent() {
        return maxConcurrent;
    }

    /** 一个用户一份状态：在跑的会话集合 + 请求引用计数。 */
    private static final class UserEntry {
        private final Set<String> sessions = new HashSet<>();
        private int requests;
    }

    /** 释放器。 */
    @FunctionalInterface
    public interface Releasable {
        void release();
    }
}
