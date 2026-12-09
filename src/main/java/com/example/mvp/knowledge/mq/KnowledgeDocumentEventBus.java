package com.example.mvp.knowledge.mq;

import com.example.mvp.knowledge.vo.KnowledgeDocumentVO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * ★ 站 29：<b>文档状态的进程内事件总线</b>（状态一变就推给 SSE 订阅者）。
 *
 * <h3>为什么要有它</h3>
 * <p>上传是异步的（MQ 消费端切块），前端要看到 {@code PENDING → READY/FAILED} 的变化。
 * 用户选了「后端推 SSE」⇒ 后端得在<b>状态真的变了的那一刻</b>推事件，
 * 而不是让前端去轮询。</p>
 *
 * <h3>★ 为什么是【进程内】而不是走 MQ</h3>
 * <p>「文档状态变了」这件事<b>本来就发生在本进程里</b>（消费者线程 → 改库 → 发布）
 * ⇒ 再过一道 MQ 只是多一次投递延迟与一次失败点。
 * 真正的 MQ 在<b>更前面</b>（切块任务本身），那条链路是跨进程的、需要重试的。</p>
 *
 * <p>⚠️ 多实例部署的语义：订阅者只会收到<b>本实例</b>处理过的文档事件
 * ⇒ 前端连的是哪个实例，就只能看到那个实例的状态变化。
 * 这对 demo 无影响（单实例），但要知道：**真要多实例，状态通知得走 MQ 或 Redis 发布订阅。</p>
 */
@Component
public class KnowledgeDocumentEventBus {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeDocumentEventBus.class);

    /** 订阅者（每个 SSE 连接一个）。 */
    private final List<Consumer<KnowledgeDocumentVO>> subscribers = new CopyOnWriteArrayList<>();

    /**
     * 发布一次状态变化。
     *
     * @param document 变化后的文档视图
     */
    public void publish(KnowledgeDocumentVO document) {
        for (Consumer<KnowledgeDocumentVO> subscriber : subscribers) {
            try {
                subscriber.accept(document);
            } catch (RuntimeException e) {
                // ★ 一个订阅者挂了不能影响其他人（也不该把上传流程带崩）
                log.warn("[knowledge] 状态推送失败（已忽略）：{}", e.getMessage());
            }
        }
    }

    /**
     * 订阅。
     *
     * @return 取消订阅的句柄（连接断开时必须调用，否则订阅者会泄漏）
     */
    public AutoCloseable subscribe(Consumer<KnowledgeDocumentVO> subscriber) {
        subscribers.add(subscriber);
        return () -> subscribers.remove(subscriber);
    }

    /** 当前订阅者数量（测试与排障用）。 */
    public int subscriberCount() {
        return subscribers.size();
    }
}
