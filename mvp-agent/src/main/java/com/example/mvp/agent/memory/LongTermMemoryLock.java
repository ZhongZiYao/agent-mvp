package com.example.mvp.agent.memory;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * ★ 站 32 阶段二：<b>长期记忆的用户级锁</b>。
 *
 * <h3>★ 这个锁【不是】正确性保证</h3>
 * <p>正确性由<b>游标 CAS</b>保证（{@link LongTermMemoryRepository#commitBackground}）：
 * 提交时只有「游标仍是我读到的那个值」才会成功，
 * 别人推进过了 ⇒ 本批直接放弃。<br>
 * ⇒ <b>锁只是「别让两个线程同时白跑一次模型调用」的优化</b>，
 * 丢了它最多多花一次调用，<b>不会写坏数据</b>。</p>
 *
 * <h3>⚠️ 单实例语义</h3>
 * <p>与本项目的 {@code SessionLock} / {@code UserConcurrencyGate} 同一口径：
 * <b>多实例部署时每个进程各算各的</b> ⇒ 真实互斥上限是 {@code N × 实例数}。
 * 但因为正确性靠 CAS，<b>这里不互斥也不会写坏数据</b>
 * ⇒ 换 Redis 锁是「省调用」，不是「修正确性」。</p>
 */
public class LongTermMemoryLock {

    /** 当前持有锁的用户。 */
    private final Set<String> held = ConcurrentHashMap.newKeySet();

    /**
     * 尝试拿锁。
     *
     * @return true = 拿到；false = 别人正在学这个用户
     */
    public boolean tryAcquire(String userId) {
        if (userId == null || userId.isBlank()) {
            return false;
        }
        return held.add(userId);
    }

    /** 释放锁。 */
    public void release(String userId) {
        if (userId != null) {
            held.remove(userId);
        }
    }

    /** 当前持锁的用户数（可观测）。 */
    public int heldCount() {
        return held.size();
    }
}
