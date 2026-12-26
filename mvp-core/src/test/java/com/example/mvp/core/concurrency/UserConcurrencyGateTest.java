package com.example.mvp.core.concurrency;

import com.example.mvp.core.exception.ClientException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 站 9：<b>单用户并发门</b>的测试 —— 最初的用户需求是「最多 5 个会话同时在跑」。
 *
 * <p><b>这几条断言是本轮最该被钉住的</b>：</p>
 * <ol>
 *   <li>上限真的生效（第 6 个被拒）；</li>
 *   <li><b>同一会话重入不重复计数</b> —— 否则「一个会话里连发两条」会被误判成两个并发；</li>
 *   <li><b>释放后槽位真的回收</b> —— 否则并发槽位泄漏，用户后续所有请求都被拒；</li>
 *   <li><b>用户条目归零即摘除</b> —— 否则 Map 随用户数无限增长（内存泄漏）。</li>
 * </ol>
 *
 * <p>★ <b>站 40</b>：用户把需求改成「<b>同时只允许 1 个会话在跑</b>」
 * （实测里多会话并发会互相干扰：回复被截断/串台，而真实场景用户只开一个会话），
 * 并补了三条：上限 1 的拒绝行为、<b>会话号为 null 的并发不能当成「重入」放行</b>、
 * 以及 null 占位释放时不能误删别人的槽位。</p>
 */
class UserConcurrencyGateTest {

    @Test
    @DisplayName("站9-01：★ 上限生效 —— 第 6 个会话被拒")
    void sixthSessionIsRejected() {
        UserConcurrencyGate gate = new UserConcurrencyGate(5);
        var leases = new java.util.ArrayList<UserConcurrencyGate.Releasable>();

        for (int i = 1; i <= 5; i++) {
            leases.add(gate.acquire("u1", "s" + i));
        }
        assertEquals(5, gate.runningSessions("u1"));

        ClientException e = assertThrows(ClientException.class,
                () -> gate.acquire("u1", "s6"),
                "第 6 个会话必须被拒绝");
        assertTrue(e.getMessage().contains("上限"), "错误信息应说明是上限，实际: " + e.getMessage());

        // 释放一个之后又可以进了
        leases.get(0).release();
        assertEquals(4, gate.runningSessions("u1"));
        leases.add(gate.acquire("u1", "s6"));
        assertEquals(5, gate.runningSessions("u1"));
    }

    @Test
    @DisplayName("站9-02：★ 同一会话重入不重复计数 —— 连发两条不该算两个并发")
    void sameSessionReentrantDoesNotDoubleCount() {
        UserConcurrencyGate gate = new UserConcurrencyGate(1);

        var first = gate.acquire("u1", "s1");
        // 同一会话的第二个请求：不该被拒，也不该把计数抬到 2
        var second = gate.acquire("u1", "s1");
        assertEquals(1, gate.runningSessions("u1"), "同一会话只算一个");

        // 但别的会话此时进不来（上限 1）
        assertThrows(ClientException.class, () -> gate.acquire("u1", "s2"));

        // 第一个请求的「无操作释放器」不该把槽位放掉 —— 槽位是会话占的
        second.release();
        assertEquals(1, gate.runningSessions("u1"),
                "重入请求结束不该释放会话槽位（否则同一会话的另一个请求会被误判超限）");

        first.release();
        assertEquals(0, gate.runningSessions("u1"));
    }

    @Test
    @DisplayName("站9-03：★ 释放后条目被摘除 —— 不随用户数无限增长（内存泄漏防线）")
    void entriesAreRemovedWhenIdle() {
        UserConcurrencyGate gate = new UserConcurrencyGate(5);

        for (int u = 0; u < 100; u++) {
            var lease = gate.acquire("user" + u, "s1");
            lease.release();
        }

        assertEquals(0, gate.trackedUsers(),
                "全部释放后不应残留任何用户条目 —— 否则长期运行会把 Map 撑爆");
    }

    @Test
    @DisplayName("站9-04：不同用户互不影响")
    void differentUsersAreIndependent() {
        UserConcurrencyGate gate = new UserConcurrencyGate(1);

        var a = gate.acquire("u1", "s1");
        var b = gate.acquire("u2", "s1");   // 不同用户，同名会话也互不干扰

        assertEquals(1, gate.runningSessions("u1"));
        assertEquals(1, gate.runningSessions("u2"));

        a.release();
        b.release();
    }

    @Test
    @DisplayName("站9-05：上限 <= 0 视为不限（防御性）")
    void nonPositiveLimitMeansUnlimited() {
        UserConcurrencyGate gate = new UserConcurrencyGate(0);
        var leases = new java.util.ArrayList<UserConcurrencyGate.Releasable>();
        for (int i = 0; i < 20; i++) {
            leases.add(gate.acquire("u1", "s" + i));
        }
        assertEquals(20, gate.runningSessions("u1"));
        leases.forEach(UserConcurrencyGate.Releasable::release);
    }

    // ── ★ 站 40：一次只允许一个对话在进行中 ───────────────────────────────

    @Test
    @DisplayName("站40-01：★ 上限 1 —— 第二个会话（不同会话号）被拒")
    void secondDifferentSessionIsRejectedWhenLimitIsOne() {
        UserConcurrencyGate gate = new UserConcurrencyGate(1);

        var first = gate.acquire("u1", "s1");
        assertEquals(1, gate.runningSessions("u1"));

        ClientException e = assertThrows(ClientException.class,
                () -> gate.acquire("u1", "s2"),
                "同时只允许一个会话在跑 ⇒ 第二个必须被拒");
        assertTrue(e.getMessage().contains("正在进行中"),
                "错误信息要说清是「已有会话在进行中」，实际: " + e.getMessage());

        first.release();
        assertEquals(0, gate.runningSessions("u1"));
        // 释放之后又可以进了
        var again = gate.acquire("u1", "s2");
        assertEquals(1, gate.runningSessions("u1"));
        again.release();
    }

    @Test
    @DisplayName("站40-02：★ 会话号为 null 的两个并发请求 ⇒ 第二个必须被拒（不能当成「同会话重入」）")
    void concurrentNewSessionsWithNullIdAreNotTreatedAsReentrant() {
        // ★ 这条是站 40 的核心防线：
        //   旧写法用 `sessions.contains(sessionId)` 判「重入」——
        //   sessionId 为 null 时，第一个请求 add(null)，
        //   第二个请求 contains(null)==true ⇒ 被当成【同一会话的重入】放行
        //   ⇒ 上限完全失效，N 个并发全放进来互相干扰。
        //   （正常路径下会话号由 resolveWritableSession 生成、不会是 null，
        //     但这扇门不能留着这个洞。）
        UserConcurrencyGate gate = new UserConcurrencyGate(1);

        var first = gate.acquire("u1", null);
        assertEquals(1, gate.runningSessions("u1"));

        assertThrows(ClientException.class, () -> gate.acquire("u1", null),
                "两个并发的「新会话」不能都被放行");

        first.release();
        assertEquals(0, gate.runningSessions("u1"), "释放后槽位要归零");
    }

    @Test
    @DisplayName("站40-03：★ 会话号为 null 的请求释放时不能误删别人的槽位")
    void nullSlotReleaseDoesNotRemoveAnotherSlot() {
        UserConcurrencyGate gate = new UserConcurrencyGate(2);

        var a = gate.acquire("u1", null);
        var b = gate.acquire("u1", "s1");
        assertEquals(2, gate.runningSessions("u1"));

        // a 释放：只该删自己那个占位，b 的槽位必须还在
        a.release();
        assertEquals(1, gate.runningSessions("u1"), "a 释放不该把 b 的槽位也删掉");

        b.release();
        assertEquals(0, gate.runningSessions("u1"));
    }
}
