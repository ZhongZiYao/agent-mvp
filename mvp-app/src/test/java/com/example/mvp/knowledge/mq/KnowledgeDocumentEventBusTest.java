package com.example.mvp.knowledge.mq;

import com.example.mvp.knowledge.vo.KnowledgeDocumentVO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 29：<b>文档状态事件总线</b>的语义用例（纯内存，零外部依赖）。
 *
 * <h3>为什么要有它</h3>
 * <p>上传是异步的（MQ 消费端切块），前端要看到 {@code PENDING → READY/FAILED} 的变化。
 * 用户选了「后端推 SSE」⇒ 后端得在<b>状态真的变了的那一刻</b>推事件。</p>
 */
class KnowledgeDocumentEventBusTest {

    private static KnowledgeDocumentVO document(String docId, String status) {
        return new KnowledgeDocumentVO(docId, "a.md", "text/markdown", 12L, status,
                0, 0, null, "admin", LocalDateTime.now(), 1);
    }

    @Test
    @DisplayName("站29-01：发布即达 —— 订阅者立刻收到变化后的文档")
    void publishReachesSubscriber() {
        KnowledgeDocumentEventBus bus = new KnowledgeDocumentEventBus();
        List<KnowledgeDocumentVO> received = new ArrayList<>();
        bus.subscribe(received::add);

        bus.publish(document("doc-1", "READY"));

        assertEquals(1, received.size());
        assertEquals("READY", received.get(0).status());
        assertEquals("doc-1", received.get(0).docId());
    }

    @Test
    @DisplayName("站29-02：退订之后不再收到（连接断开必须能退订，否则订阅者会泄漏）")
    void unsubscribeStopsDelivery() throws Exception {
        KnowledgeDocumentEventBus bus = new KnowledgeDocumentEventBus();
        List<KnowledgeDocumentVO> received = new ArrayList<>();
        AutoCloseable subscription = bus.subscribe(received::add);

        subscription.close();
        bus.publish(document("doc-1", "READY"));

        assertTrue(received.isEmpty(), "退订后不该再收到：" + received.size());
        assertEquals(0, bus.subscriberCount());
    }

    @Test
    @DisplayName("站29-03：一个订阅者抛异常，不影响其他订阅者与发布方")
    void aBrokenSubscriberDoesNotBreakOthers() {
        KnowledgeDocumentEventBus bus = new KnowledgeDocumentEventBus();
        List<KnowledgeDocumentVO> received = new ArrayList<>();
        bus.subscribe(document -> {
            throw new IllegalStateException("连接已断开");
        });
        bus.subscribe(received::add);

        bus.publish(document("doc-1", "FAILED"));

        assertEquals(1, received.size(), "健康的订阅者仍应收到事件");
        assertEquals("FAILED", received.get(0).status());
    }

    @Test
    @DisplayName("站29-04：多个订阅者各自收到一份（多标签页/多实例本地）")
    void multipleSubscribersEachGetOne() {
        KnowledgeDocumentEventBus bus = new KnowledgeDocumentEventBus();
        List<KnowledgeDocumentVO> first = new ArrayList<>();
        List<KnowledgeDocumentVO> second = new ArrayList<>();
        bus.subscribe(first::add);
        bus.subscribe(second::add);

        bus.publish(document("doc-1", "READY"));

        assertEquals(1, first.size());
        assertEquals(1, second.size());
        assertEquals(2, bus.subscriberCount());
    }
}
