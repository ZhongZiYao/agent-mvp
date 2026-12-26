package com.example.mvp.core.concurrency;

import com.example.mvp.core.exception.ClientException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 站 9：<b>会话串行锁</b>的测试。
 *
 * <p>核心断言两条：<b>同会话互斥</b>、<b>引用计数归零即摘除</b>
 * （后者是生产级客服系统注释里写明的真实内存泄漏防线）。</p>
 */
class SessionLockTest {

    @Test
    @DisplayName("站9-06：★ 同一会话互斥 —— 第二个请求必须等第一个释放")
    void sameSessionIsMutuallyExclusive() throws Exception {
        SessionLock lock = new SessionLock(5);

        var first = lock.acquire("s1");

        AtomicInteger entered = new AtomicInteger(0);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);

        Thread other = new Thread(() -> {
            started.countDown();
            var lease = lock.acquire("s1");
            entered.incrementAndGet();
            lease.release();
            done.countDown();
        });
        other.start();

        assertTrue(started.await(2, TimeUnit.SECONDS));
        // 给第二个线程一点时间确认它被挡住了
        Thread.sleep(150);
        assertEquals(0, entered.get(), "第一个没释放之前，第二个不得进入临界区");

        first.release();
        assertTrue(done.await(2, TimeUnit.SECONDS), "第一个释放后第二个应当进入");
        assertEquals(1, entered.get());
    }

    @Test
    @DisplayName("站9-07：不同会话互不阻塞")
    void differentSessionsDoNotBlock() {
        SessionLock lock = new SessionLock(5);

        var a = lock.acquire("s1");
        var b = lock.acquire("s2");   // 不阻塞
        var c = lock.acquire("s3");

        a.release();
        b.release();
        c.release();
    }

    @Test
    @DisplayName("站9-08：★ 条目归零即摘除 —— 不随会话数无限增长（内存泄漏防线）")
    void entriesAreRemovedWhenIdle() {
        SessionLock lock = new SessionLock(5);

        for (int i = 0; i < 100; i++) {
            lock.acquire("session" + i).release();
        }

        assertEquals(0, lock.trackedSessions(),
                "全部释放后不应残留任何会话条目 —— 否则长期运行会把 Map 撑爆");
    }

    @Test
    @DisplayName("站9-09：等锁超时会抛业务异常（而不是无限等）")
    void timeoutThrowsBusinessException() throws Exception {
        SessionLock lock = new SessionLock(1);   // 只等 1 秒

        var held = lock.acquire("s1");

        long start = System.currentTimeMillis();
        ClientException e = assertThrows(ClientException.class, () -> lock.acquire("s1"));
        long elapsed = System.currentTimeMillis() - start;

        assertTrue(e.getMessage().contains("忙") || e.getMessage().contains("稍后"),
                "错误信息应说明会话忙，实际: " + e.getMessage());
        assertTrue(elapsed >= 900, "应当真的等了约 1 秒，实际: " + elapsed + "ms");

        // ⚠️ 超时后条目不能泄漏
        held.release();
        assertEquals(0, lock.trackedSessions(), "超时路径也不应残留条目");
    }
}
