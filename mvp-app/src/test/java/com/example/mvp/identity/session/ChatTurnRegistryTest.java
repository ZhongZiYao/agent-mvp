package com.example.mvp.identity.session;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 42：<b>turn 事件日志 + 续订</b>的契约。
 *
 * <h3>钉住的行为（业界标准的 SSE 续订）</h3>
 * <ol>
 *   <li><b>一轮 = 一条只追加的事件日志</b>：帧按 seq 递增追加，顺序不变；</li>
 *   <li><b>续订 = 重放 + 实时</b>：带 {@code lastSeq} 回来 ⇒ 只补它没收到的那几帧；</li>
 *   <li><b>不重不漏</b>：每个订阅者记着自己的游标 ⇒ 重复的帧被去重；</li>
 *   <li><b>跑完之后仍可续订</b>：刷新回来晚一点，也能拿到最后的 done 帧。</li>
 * </ol>
 */
class ChatTurnRegistryTest {

    @Test
    @DisplayName("站42-01：★ 一轮 = 只追加的事件日志（seq 递增、顺序不变）")
    void framesAreAppendOnlyWithIncreasingSeq() {
        ChatTurnRegistry registry = new ChatTurnRegistry();
        String turnId = registry.openTurn("u1", "s1");
        ChatTurnRegistry.Turn turn = registry.turn(turnId);
        assertNotNull(turn);

        long s1 = registry.publish(turn, "delta", "第一段");
        long s2 = registry.publish(turn, "delta", "第二段");
        long s3 = registry.publish(turn, "done", "完整答复");

        assertEquals(1L, s1);
        assertEquals(2L, s2);
        assertEquals(3L, s3);
        assertEquals(3, turn.frameCount());
    }

    @Test
    @DisplayName("站42-02：★ 续订只补【没收到的那几帧】（lastSeq 之后）")
    void resumeReplaysOnlyMissedFrames() {
        ChatTurnRegistry registry = new ChatTurnRegistry();
        String turnId = registry.openTurn("u1", "s1");
        ChatTurnRegistry.Turn turn = registry.turn(turnId);
        registry.publish(turn, "delta", "第一段");
        registry.publish(turn, "delta", "第二段");
        registry.publish(turn, "done", "完整答复");

        List<Long> replayed = registry.subscribe(turn, new SseEmitter(0L), 1L, () -> { }, () -> { });

        assertEquals(List.of(2L, 3L), replayed, "只该补 seq>1 的两帧");
    }

    @Test
    @DisplayName("站42-03：★ 实时推送与重放不重复（订阅者的游标去重）")
    void livePublishIsNotDuplicatedForResumedSubscriber() {
        ChatTurnRegistry registry = new ChatTurnRegistry();
        String turnId = registry.openTurn("u1", "s1");
        ChatTurnRegistry.Turn turn = registry.turn(turnId);
        registry.publish(turn, "delta", "第一段");

        // 先订阅（从头重放 ⇒ 收到第 1 帧），再实时来一帧 ⇒ 只应多这一帧
        List<Long> replayed = registry.subscribe(turn, new SseEmitter(0L), 0L, () -> { }, () -> { });
        assertEquals(List.of(1L), replayed);

        long live = registry.publish(turn, "delta", "第二段");
        assertEquals(2L, live, "实时帧的 seq 继续往后排");
        assertEquals(2, turn.frameCount());
    }

    @Test
    @DisplayName("站42-04：★ 这一轮跑完后仍可续订（拿到 done 帧）—— 刷新回来晚一点也能看到终稿")
    void finishedTurnCanStillBeResumed() {
        ChatTurnRegistry registry = new ChatTurnRegistry();
        String turnId = registry.openTurn("u1", "s1");
        ChatTurnRegistry.Turn turn = registry.turn(turnId);
        registry.publish(turn, "delta", "正文");
        registry.completeTurn(turnId, "完整答复");
        assertTrue(turn.done());
        assertEquals("完整答复", turn.reply());

        boolean[] finished = { false };
        List<Long> replayed = registry.subscribe(turn, new SseEmitter(0L), 0L,
                () -> { }, () -> finished[0] = true);

        assertEquals(List.of(1L), replayed, "跑完了也要把最后一帧重放给晚到的连接");
        assertTrue(finished[0], "已经跑完 ⇒ 续订的连接要立刻收尾");
    }

    @Test
    @DisplayName("站42-05：★ 归属校验 —— 别人的 turn 续订不到")
    void turnBelongsToItsOwner() {
        ChatTurnRegistry registry = new ChatTurnRegistry();
        String turnId = registry.openTurn("u-alice", "s1");
        ChatTurnRegistry.Turn turn = registry.turn(turnId);

        assertEquals("u-alice", turn.userId());
        assertNull(registry.turn("turn-不存在"));
        assertFalse(registry.isRunning("turn-不存在"));
        assertTrue(registry.isRunning(turnId));
    }

    @Test
    @DisplayName("站43-01：★ 刷新后能问出「这个用户当前在跑哪一轮」（第一帧还没来也要能答）")
    void activeTurnIsDiscoverableBeforeFirstFrame() {
        ChatTurnRegistry registry = new ChatTurnRegistry();
        // ★ 这一轮才刚开（= 请求刚进来、第一帧还没产生）
        String turnId = registry.openTurn("u-alice", "s-1");
        ChatTurnRegistry.Turn turn = registry.turn(turnId);

        assertNotNull(registry.activeTurnFor("u-alice"),
                "★ 请求进来就登记了 ⇒ 第一帧还没来也问得到（本地模型慢时的救命稻草）");
        assertNull(registry.activeTurnFor("u-bob"), "别人的用户问不到");

        // 这一轮跑完了 ⇒ 撤下登记（但 turn 本体留着供晚到的续订重放）
        registry.completeTurn(turnId, "完整答复");
        assertNull(registry.activeTurnFor("u-alice"), "跑完了就不该再有「进行中」");
        assertNotNull(registry.turn(turnId), "但 turn 本体还在（晚到的续订还要能重放 done 帧）");
    }

    @Test
    @DisplayName("站43-02：★ 同一用户开新的一轮 ⇒ 登记指向最新那轮")
    void latestTurnWinsForSameUser() {
        ChatTurnRegistry registry = new ChatTurnRegistry();
        String first = registry.openTurn("u-alice", "s-1");
        registry.completeTurn(first, "第一轮");
        String second = registry.openTurn("u-alice", "s-2");

        assertEquals(second, registry.activeTurnFor("u-alice").turnId());
        assertNull(registry.activeTurnFor("u-alice").reply(), "新一轮还没跑完");
    }

    @Test
    @DisplayName("站45-01：★ 推送失败的订阅者【立刻退订】—— 狂点刷新不会堆死连接")
    void deadSubscriberIsRemovedOnSendFailure() {
        ChatTurnRegistry registry = new ChatTurnRegistry();
        String turnId = registry.openTurn("u1", "s1");
        ChatTurnRegistry.Turn turn = registry.turn(turnId);

        // 一个已经关闭的 emitter（= 刷新之后旧连接已死）
        SseEmitter dead = new SseEmitter(0L);
        dead.complete();
        registry.subscribe(turn, dead, 0L, () -> { }, () -> { });
        assertEquals(1, registry.subscriberCount(turnId));

        // 再推一帧 ⇒ 推给死连接 ⇒ 失败 ⇒ 必须退订
        registry.publish(turn, "delta", "正文");

        assertEquals(0, registry.subscriberCount(turnId),
                "★ 死订阅者必须被退订 —— 否则狂点刷新会让每一帧都对着 N-1 个死连接发（越刷越慢）");
    }

    @Test
    @DisplayName("站45-02：★ 这一轮结束后清空订阅者（别让死连接挂在完成的 turn 上）")
    void completedTurnClearsSubscribers() {
        ChatTurnRegistry registry = new ChatTurnRegistry();
        String turnId = registry.openTurn("u1", "s1");
        ChatTurnRegistry.Turn turn = registry.turn(turnId);
        registry.subscribe(turn, new SseEmitter(0L), 0L, () -> { }, () -> { });
        assertEquals(1, registry.subscriberCount(turnId));

        registry.completeTurn(turnId, "答复");

        assertEquals(0, registry.subscriberCount(turnId));
        assertNotNull(registry.turn(turnId), "但 turn 本体还要留着（晚到的续订要能重放 done 帧）");
    }

    @Test
    @DisplayName("站45-03：★ 订阅者有上限（狂点刷新的硬保险）")
    void subscriberCountIsCapped() {
        ChatTurnRegistry registry = new ChatTurnRegistry();
        String turnId = registry.openTurn("u1", "s1");
        ChatTurnRegistry.Turn turn = registry.turn(turnId);

        for (int i = 0; i < 40; i++) {
            registry.subscribe(turn, new SseEmitter(0L), 0L, () -> { }, () -> { });
        }

        assertTrue(registry.subscriberCount(turnId) <= 32,
                "订阅者必须有上限（当前 " + registry.subscriberCount(turnId) + "）");
    }

    @Test
    @DisplayName("站46-01：★ 连接一断就 detach（不用等下一帧才发现死连接）")
    void detachRemovesSubscriberImmediately() {
        ChatTurnRegistry registry = new ChatTurnRegistry();
        String turnId = registry.openTurn("u1", "s1");
        ChatTurnRegistry.Turn turn = registry.turn(turnId);

        SseEmitter emitter = new SseEmitter(0L);
        registry.subscribe(turn, emitter, 0L, () -> { }, () -> { });
        assertEquals(1, registry.subscriberCount(turnId));

        // ★ 模拟「浏览器刷新」：容器断开 ⇒ controller 调 detach
        registry.detach(turn, emitter);

        assertEquals(0, registry.subscriberCount(turnId),
                "★ 连接一断就要退订 —— 否则下一帧还要先撞一遍这个死连接");
    }

    @Test
    @DisplayName("站42-06：★ framesSince 能取到游标之后的帧（排障/测试用）")
    void framesSinceReturnsFramesAfterCursor() {
        ChatTurnRegistry registry = new ChatTurnRegistry();
        ChatTurnRegistry.Turn turn = registry.turn(registry.openTurn("u1", "s1"));
        registry.publish(turn, "delta", "一");
        registry.publish(turn, "delta", "二");

        List<ChatTurnRegistry.Frame> after = turn.framesSince(1L);
        assertEquals(1, after.size());
        assertEquals(2L, after.get(0).seq());
        assertEquals("delta", after.get(0).eventName());
    }
}
