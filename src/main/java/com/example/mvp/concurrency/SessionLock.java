package com.example.mvp.concurrency;

import com.example.mvp.common.ErrorCode;
import com.example.mvp.exception.ClientException;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * 会话串行锁 —— <b>同一个 sessionId 的并发请求排队</b>。
 *
 * <h3>为什么需要它</h3>
 * <p>框架按 {@code (userId, sessionId)} 缓存对话状态。同一会话的两个请求并发进来，
 * 会<b>同时读写同一份状态</b>：轻则回复串台，重则状态写坏。</p>
 *
 * <h3>★★ 照 customer_work 的实现，重点是「引用计数 + 归零即摘除」</h3>
 * <p>customer_work 的注释里写明了一个<b>真实内存泄漏</b>：
 * 「原来每见一个新 sessionId 就往 Map 里放一个 Semaphore 且永不移除，
 * 长期运行会把会话数累积成内存泄漏」。</p>
 *
 * <p>所以本实现在 acquire 时给条目计数 +1、release 时 -1，<b>归零即从 Map 摘除</b>。
 * 用 {@code compute} 保证「计数」与「移除」是<b>同一次原子操作</b>，
 * 不会与正在进入的请求擦身而过。</p>
 *
 * <p><b>⚠️ 这是「单会话串行」，不是「单用户并发上限」</b> ——
 * 后者在 {@link UserConcurrencyGate}。两者是不同的问题。</p>
 */
public class SessionLock {

    private final Map<String, Entry> locks = new ConcurrentHashMap<>();

    /** 等锁的最长秒数；<=0 表示无限等。 */
    private final long waitSeconds;

    public SessionLock(long waitSeconds) {
        this.waitSeconds = waitSeconds <= 0 ? Long.MAX_VALUE : waitSeconds;
    }

    /**
     * 拿锁。
     *
     * @param sessionId 会话号
     * @return 释放器（<b>必须在 finally 里调用</b>）
     * @throws ClientException 等锁超时
     */
    public Releasable acquire(String sessionId) {
        Entry entry = locks.compute(sessionId, (k, existing) -> {
            Entry e = existing == null ? new Entry() : existing;
            e.users++;                       // ★ 等待者计数
            return e;
        });
        try {
            if (waitSeconds == Long.MAX_VALUE) {
                entry.semaphore.acquire();
            } else if (!entry.semaphore.tryAcquire(waitSeconds, TimeUnit.SECONDS)) {
                releaseEntry(sessionId);
                throw new ClientException(ErrorCode.SESSION_LOCK_TIMEOUT,
                        "会话正忙，请稍后再试：" + sessionId);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            releaseEntry(sessionId);
            throw new ClientException(ErrorCode.SESSION_LOCK_TIMEOUT, "等锁被中断：" + sessionId);
        }
        return () -> {
            entry.semaphore.release();
            releaseEntry(sessionId);
        };
    }

    /** 使用者计数减一，归零即摘除条目（与 acquire 的 compute 互斥，不会漏删或误删）。 */
    private void releaseEntry(String sessionId) {
        locks.compute(sessionId, (k, existing) -> {
            if (existing == null) {
                return null;
            }
            existing.users--;
            return existing.users <= 0 ? null : existing;
        });
    }

    /** 当前跟踪的会话数（测试用：验证锁对象确实被回收）。 */
    public int trackedSessions() {
        return locks.size();
    }

    /** 一个会话一把锁 + 使用者计数。 */
    private static final class Entry {
        private final Semaphore semaphore = new Semaphore(1);
        private int users;
    }

    /** 释放器。 */
    @FunctionalInterface
    public interface Releasable {
        void release();
    }
}
