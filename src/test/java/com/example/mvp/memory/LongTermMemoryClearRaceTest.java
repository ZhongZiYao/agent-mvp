package com.example.mvp.memory;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 32 阶段六：<b>「清空全部」与「在飞行的后台抽取」的竞态</b>。
 *
 * <p><b>竞态怎么发生的</b>：</p>
 * <pre>
 *   T0  抽取器读游标 C、读记忆列表、一批发言
 *   T1  用户点「清空全部」⇒ 记忆被删光
 *   T2  抽取器提交：CAS 期望的仍是 C ⇒ 【CAS 照样通过】⇒ 记忆被写回来
 * </pre>
 * ⇒ 实测复现过：清空后记忆又出现了 2 条。
 * ⇒ 修法：<b>清空时把游标推进到当前水位</b> ⇒ T2 的 CAS 必然失败 ⇒ 那批被放弃。</p>
 */
class LongTermMemoryClearRaceTest {

    private static LongTermMemoryDecision add(String content) {
        return new LongTermMemoryDecision(LongTermMemoryDecision.Action.ADD, null, content,
                LongTermMemoryItem.Category.PREFERENCE, null, null);
    }

    private static LongTermMemoryEdit edit(String content) {
        return LongTermMemoryEdit.plan(List.of(),
                List.of(add(content)), 1500);
    }

    @Test
    @DisplayName("★★ 核心：在飞行的抽取批次提交时 CAS 失败 ⇒ 不会把记忆写回来")
    void inflightExtractionCannotWriteBackAfterClear() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        repository.put("u1", "清空前就有的记忆");
        repository.ensureCursor("u1");
        // ★ 抽取器在 T0 读到的游标（旧值）
        String cursorSeenByExtractor = repository.loadCursor("u1").lastMessageId();

        // ── T1：用户清空全部，并推进游标到当前水位 ──
        int removed = repository.clearAllAndAdvanceCursor("u1", "20");

        assertEquals(1, removed, "清空应该删掉那条记忆");
        assertTrue(repository.contentsByUser().getOrDefault("u1", List.of()).isEmpty());

        // ── T2：在飞行的抽取器拿【旧游标】来提交 ⇒ 必须失败 ──
        boolean committed = repository.commitBackground("u1", cursorSeenByExtractor, "20", edit("抽取器想写回来的记忆"));

        assertFalse(committed, "游标已被推进 ⇒ 在飞批次的 CAS 必须失败");
        assertTrue(repository.contentsByUser().getOrDefault("u1", List.of()).isEmpty(),
                "清空之后，那批在飞行的抽取【不能】把记忆写回来");
    }

    @Test
    @DisplayName("★ 清空后游标行【保留】且值已推进 ⇒ 下次学习不会从头重学历史")
    void cursorRowSurvivesClear() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        repository.put("u1", "记忆");
        repository.ensureCursor("u1");

        repository.clearAllAndAdvanceCursor("u1", "20");

        var cursor = repository.loadCursor("u1");
        assertTrue(cursor != null, "游标行必须保留（删掉会让下次学习从第一条消息重学）");
        assertEquals("20", cursor.lastMessageId(), "游标必须已推进到当前水位");
    }

    @Test
    @DisplayName("★ 清空后新批次的提交正常成功（清空没有把功能弄坏）")
    void newBatchAfterClearStillCommits() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        repository.put("u1", "记忆");
        repository.ensureCursor("u1");
        repository.clearAllAndAdvanceCursor("u1", "20");

        boolean committed = repository.commitBackground("u1", "20", "25", edit("清空之后新学到的记忆"));

        assertTrue(committed, "清空之后的正常批次必须能提交");
        assertEquals(List.of("清空之后新学到的记忆"), repository.contentsByUser().get("u1"));
    }

    @Test
    @DisplayName("★★ 真并发：清空与提交同时发生 ⇒ 不抛异常、状态始终自洽")
    void concurrentClearAndCommitStayConsistent() throws Exception {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        repository.ensureCursor("u1");
        int rounds = 200;
        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(rounds);
        AtomicInteger committed = new AtomicInteger();
        AtomicBoolean failedUnexpectedly = new AtomicBoolean();

        for (int i = 0; i < rounds; i++) {
            final int n = i;
            pool.submit(() -> {
                try {
                    start.await();
                    if (n % 2 == 0) {
                        // 清空 + 推进游标
                        repository.clearAllAndAdvanceCursor("u1", String.valueOf(1000 + n));
                    } else {
                        // 在飞行的抽取器：拿一个可能过期的游标提交
                        boolean ok = repository.commitBackground("u1", String.valueOf(n),
                                String.valueOf(2000 + n), edit("并发写入 " + n));
                        if (ok) {
                            committed.incrementAndGet();
                        }
                    }
                } catch (Exception e) {
                    failedUnexpectedly.set(true);
                } finally {
                    done.countDown();
                }
            });
        }
        start.countDown();
        assertTrue(done.await(30, TimeUnit.SECONDS), "并发用例没跑完");
        pool.shutdownNow();

        assertFalse(failedUnexpectedly.get(), "并发路径不该抛异常");
        // ★ 自洽性：库里条数【不会超过】成功提交次数
        int stored = repository.contentsByUser().getOrDefault("u1", List.of()).size();
        assertTrue(stored <= committed.get(),
                "库里条数 " + stored + " 不该超过成功提交数 " + committed.get());
    }
}
