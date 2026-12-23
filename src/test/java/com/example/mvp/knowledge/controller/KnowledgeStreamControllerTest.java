package com.example.mvp.knowledge.controller;

import com.example.mvp.knowledge.mq.KnowledgeDocumentEventBus;
import com.example.mvp.knowledge.service.KnowledgeAdminService;
import com.example.mvp.knowledge.vo.KnowledgeDocumentVO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ★ 站 39：<b>批量上传时前端状态不刷新</b>的修复契约。
 *
 * <h3>★ 现象（用户实测：20 多份大批量才出现）</h3>
 * <p>数据库里文档已经 READY，管理台界面还显示「待处理」，必须手动刷新。</p>
 *
 * <h3>★ 根因（两个叠加）</h3>
 * <ol>
 *   <li><b>{@code SseEmitter} 不是线程安全的</b>：批量上传时多个消费线程同时 {@code send}
 *       ⇒ 抛 {@code IllegalStateException} ⇒ 原实现直接 {@code complete()} 把连接结束掉。
 *       （小批量时事件少、发送是串行的 ⇒ 看不出来。）</li>
 *   <li><b>重连后没有任何状态补偿</b>：断线窗口内的状态变化永久丢失 ⇒
 *       界面永远停在旧值。</li>
 * </ol>
 *
 * <h3>★ 修法</h3>
 * <ul>
 *   <li>每条连接一把锁 ⇒ send 串行化（不再被并发写打断）；</li>
 *   <li><b>连接建立即推一帧【全量快照】</b> ⇒ 任何丢过的事件都能自愈。</li>
 * </ul>
 */
class KnowledgeStreamControllerTest {

    private KnowledgeDocumentVO doc(String docId, String status) {
        // ★ KnowledgeDocumentVO 是 record（不可变）⇒ 用规范构造器，不用 setter
        return new KnowledgeDocumentVO(docId, docId + ".md", "text/markdown", 10L,
                status, 1, 1, null, "admin", java.time.LocalDateTime.now(), 1);
    }

    @Test
    @DisplayName("站39-01：★ 连上就要取一次全量快照（断线期间丢的事件靠它补回来）")
    void streamPushesSnapshotOnConnect() {
        KnowledgeAdminService adminService = mock(KnowledgeAdminService.class);
        when(adminService.list(anyInt())).thenReturn(List.of(doc("doc-1", "READY")));

        KnowledgeStreamController controller =
                new KnowledgeStreamController(new KnowledgeDocumentEventBus(), adminService);
        SseEmitter emitter = controller.stream();

        assertInstanceOf(SseEmitter.class, emitter);
        verify(adminService).list(anyInt());
    }

    @Test
    @DisplayName("站39-02：★ 批量并发发布不把订阅者带崩（事件总线层）")
    void concurrentPublishDoesNotBreakSubscribers() throws Exception {
        KnowledgeDocumentEventBus bus = new KnowledgeDocumentEventBus();
        // ★ 收集器必须线程安全 —— ★ 这正是本 bug 的机理：
        //   订阅者回调是在【发布线程】里被调用的 ⇒ 回调里做的一切（SSE 的 send）都是并发的。
        //   （第一版这里用 ArrayList ⇒ 自己丢了 4 条 ⇒ 假阴性）
        List<KnowledgeDocumentVO> received = new java.util.concurrent.CopyOnWriteArrayList<>();
        bus.subscribe(received::add);

        int threads = 8;
        int perThread = 5;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        for (int t = 0; t < threads; t++) {
            pool.submit(() -> {
                start.await();
                for (int i = 0; i < perThread; i++) {
                    bus.publish(doc("doc-" + i, "READY"));
                }
                return null;
            });
        }
        start.countDown();
        pool.shutdown();
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS), "并发发布应当收敛");

        assertEquals(threads * perThread, received.size(),
                "每个订阅者都应当收到全部事件（批量上传时一次会推很多帧）");
    }

    @Test
    @DisplayName("站39-03：★ 一个订阅者抛异常不影响其它订阅者")
    void oneFailingSubscriberDoesNotAffectOthers() {
        KnowledgeDocumentEventBus bus = new KnowledgeDocumentEventBus();
        List<KnowledgeDocumentVO> received = new ArrayList<>();
        bus.subscribe(received::add);
        bus.subscribe(v -> {
            throw new IllegalStateException("这个订阅者坏了");
        });

        bus.publish(doc("doc-1", "READY"));

        assertEquals(1, received.size(), "好的订阅者照样收到事件");
    }

    @Test
    @DisplayName("站39-04：★ 状态变了 ⇒ 周期快照补推一帧（丢事件也能自愈）")
    void periodicSnapshotPushesWhenStateChanged() {
        KnowledgeAdminService adminService = mock(KnowledgeAdminService.class);
        // 第一次 list 是「连接建立时」的那一帧；之后是「状态变了」的那一帧
        when(adminService.list(anyInt())).thenReturn(
                List.of(doc("doc-1", "READY")),
                List.of(doc("doc-1", "READY"), doc("doc-2", "PENDING")),
                List.of(doc("doc-1", "READY"), doc("doc-2", "PENDING")));

        KnowledgeStreamController controller =
                new KnowledgeStreamController(new KnowledgeDocumentEventBus(), adminService, 0L);
        controller.stream();

        assertEquals(1, controller.pushSnapshotIfChanged(),
                "库里多了一份文档 ⇒ 应当给前端补推一帧快照");
        assertEquals(0, controller.pushSnapshotIfChanged(),
                "状态没变 ⇒ 不该推（否则就是无谓流量）");
        controller.shutdown();
    }

    @Test
    @DisplayName("站39-05：★ 没有连接时不查库（不空转）")
    void noSessionMeansNoQuery() {
        KnowledgeAdminService adminService = mock(KnowledgeAdminService.class);
        KnowledgeStreamController controller =
                new KnowledgeStreamController(new KnowledgeDocumentEventBus(), adminService, 0L);

        assertEquals(0, controller.pushSnapshotIfChanged());
        verify(adminService, org.mockito.Mockito.never()).list(anyInt());
        controller.shutdown();
    }

    @Test
    @DisplayName("站39-06：★ 状态指纹只认真正影响界面的字段")
    void signatureTracksStatusAndCounts() {
        String a = KnowledgeStreamController.signature(List.of(doc("doc-1", "READY")));
        String b = KnowledgeStreamController.signature(List.of(doc("doc-1", "PENDING")));
        String c = KnowledgeStreamController.signature(List.of(doc("doc-1", "READY")));
        assertNotEquals(a, b, "状态变了指纹必须变");
        assertEquals(a, c, "同样的内容指纹必须一样");
    }
}
