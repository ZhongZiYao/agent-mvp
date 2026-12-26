package com.example.mvp.knowledge.api;

import com.example.mvp.knowledge.mq.KnowledgeDocumentEventBus;
import com.example.mvp.knowledge.management.KnowledgeAdminService;
import com.example.mvp.knowledge.vo.KnowledgeDocumentVO;
import com.example.mvp.identity.security.RequireAdmin;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import jakarta.annotation.PreDestroy;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

/**
 * ★ 站 29：<b>文档状态的 SSE 推送</b>（上传后前端不用轮询）。
 *
 * <h3>★ 为什么用 {@code SseEmitter} 而不是 WebFlux 的 {@code Flux}</h3>
 * <p>本站是 <b>Spring MVC</b>（站 7 的技术栈调整）⇒ 流式响应就用
 * {@code org.springframework.web.servlet.mvc.method.annotation.SseEmitter}，
 * 与 H5 的聊天流同一套（站 16 的做法）。</p>
 *
 * <h3>⚠️ 前端必须用 fetch + ReadableStream，不能用 EventSource</h3>
 * <p>{@code EventSource} <b>不能自定义请求头</b> ⇒ 带不了 {@code Authorization}
 * ⇒ 这个端点会被鉴权拦截器挡下。H5 的聊天流早就有这个约束（{@code api/chatStream.ts} 的注释
 * 里写着），admin 端照抄那条做法即可。</p>
 *
 * <h3>★ 站 39：为什么加【周期性快照】</h3>
 * <p>【实测】20 份批量上传的端到端跑下来，<b>有 3 份的 READY 事件没推到前端</b>
 * （库里是 READY、界面停在「待处理」⇒ 用户看到的正是这个 bug）。逐条查下来，
 * 事件可能丢在三个地方，<b>都不是「前端没接住」</b>：</p>
 * <ol>
 *   <li><b>连接被并发写打断</b>：{@code SseEmitter} 非线程安全，多个消费线程同时
 *       {@code send} 会抛 {@code IllegalStateException} ⇒ 连接被结束 ⇒ 后续事件全丢。</li>
 *   <li><b>消息被别的实例消费了</b>：状态事件走的是<b>进程内</b>事件总线
 *       （{@code KnowledgeDocumentEventBus}）。本机同时跑着两个应用实例
 *       （IDEA 起的 8088 + 临时实例）且<b>共用同一个 MQ 消费组</b> ⇒
 *       消息被谁抢到就在谁那边解析 ⇒ <b>另一边的 SSE 永远收不到那个状态变化</b>。</li>
 *   <li><b>消费线程被中断</b>：解析过程中线程被取消 ⇒ 那一次消费抛异常 ⇒ 文档先被标 FAILED。</li>
 * </ol>
 * <p>前两条都不是「保证一帧不落」能解决的 ⇒ 改成<b>不依赖单帧</b>：
 * ① 每条连接一把锁，send 串行化（连接不再被写坏）；
 * ② 连上即推一帧全量快照（断线窗口内的变化立刻补回）；
 * ③ <b>每 5 秒比一次「状态指纹」，变了就再推一帧快照</b>
 * ⇒ 任何一次丢事件，最迟 5 秒自愈，界面不再需要手动刷新。</p>
 */
@RestController
@ConditionalOnProperty(name = "mvp.knowledge.enabled", havingValue = "true")
@RequestMapping("/api/knowledge")
@RequireAdmin
public class KnowledgeStreamController {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeStreamController.class);

    /** SSE 连接的存活时间：0 = 不超时（浏览器断开时靠 onCompletion 清理）。 */
    private static final long TIMEOUT_MILLIS = 0L;

    /**
     * 快照带多少份文档。
     *
     * <p>★ 必须与前端列表接口的上限一致（{@code GET /api/knowledge/documents} 默认 50，
     * 前端也只拉 50 条）⇒ 否则「快照替换整表」之后行数会和手动刷新对不上。</p>
     */
    private static final int SNAPSHOT_LIMIT = 50;

    /** 周期性快照的间隔（毫秒）—— 丢事件时的自愈上限。 */
    static final long SNAPSHOT_INTERVAL_MILLIS = 5000L;

    private final KnowledgeDocumentEventBus eventBus;
    private final KnowledgeAdminService adminService;

    /** 活着的连接（周期性快照按连接逐个推）。 */
    private final List<StreamSession> sessions = new CopyOnWriteArrayList<>();

    /** 周期性快照的调度器（单线程守护线程）。 */
    private final ScheduledExecutorService scheduler;

    /**
     * 生产构造器（Spring 用它）。
     *
     * <p>★ 必须显式标 {@code @Autowired}：下面还有一个测试用的三参构造器，
     * 两个构造器并存时 Spring 无法自行选择（报 "No default constructor found"）。</p>
     */
    @Autowired
    public KnowledgeStreamController(KnowledgeDocumentEventBus eventBus,
                                    KnowledgeAdminService adminService) {
        this(eventBus, adminService, SNAPSHOT_INTERVAL_MILLIS);
    }

    /**
     * 测试用构造器：间隔可配（传 0 = 不启周期任务）。
     *
     * @param snapshotIntervalMillis 周期性快照间隔；0 表示只推「连接建立时」那一帧
     */
    KnowledgeStreamController(KnowledgeDocumentEventBus eventBus,
                              KnowledgeAdminService adminService,
                              long snapshotIntervalMillis) {
        this.eventBus = eventBus;
        this.adminService = adminService;
        this.scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "knowledge-snapshot");
            thread.setDaemon(true);
            return thread;
        });
        if (snapshotIntervalMillis > 0) {
            scheduler.scheduleAtFixedRate(this::pushSnapshotIfChanged,
                    snapshotIntervalMillis, snapshotIntervalMillis, TimeUnit.MILLISECONDS);
        }
    }

    @PreDestroy
    void shutdown() {
        scheduler.shutdownNow();
    }

    /**
     * 订阅文档状态变化。
     *
     * <p>帧格式：{@code event: document} + {@code data: <KnowledgeDocumentVO 的 JSON>}；
     * 全量快照帧是 {@code event: snapshot} + {@code data: <文档数组>}。</p>
     */
    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream() {
        SseEmitter emitter = new SseEmitter(TIMEOUT_MILLIS);
        StreamSession session = new StreamSession(emitter);
        sessions.add(session);
        // ★ 站 39：SseEmitter【不是线程安全的】—— 批量上传时多个消费线程会同时 send
        //   ⇒ 并发写会抛 IllegalStateException ⇒ 原实现直接 emitter.complete()
        //   ⇒ 连接被结束 ⇒ 前端重连后【拿不到断线期间的状态】⇒
        //   「数据库里 READY、界面还显示待处理」⇒ 手动刷新才看得到。
        //   ⇒ 这把锁把 send 串行化（每条连接一把，不影响别的连接）。
        AutoCloseable subscription = eventBus.subscribe(session::sendDocument);
        Runnable cleanup = () -> {
            session.close();
            sessions.remove(session);
            try {
                subscription.close();
            } catch (Exception e) {
                log.debug("[knowledge] 取消订阅失败：{}", e.getMessage());
            }
        };
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(error -> cleanup.run());
        // ★ 先发一条「连上了」的握手帧 ⇒ 前端能立刻确认通道已建立（而不是干等第一条业务帧）
        if (!session.sendRaw(SseEmitter.event().name("ready").data("ok"))) {
            cleanup.run();
            return emitter;
        }
        // ★ 站 39：再推一帧【全量快照】⇒ 任何丢过的事件都能自愈
        //   （丢事件的原因：连接被并发 send 打断、或断线窗口内文档状态变了）
        //   ⇒ 前端收到 snapshot 就整表替换 ⇒ 不再依赖「一帧不落」。
        session.sendSnapshot(loadDocuments());
        return emitter;
    }

    /**
     * ★ 站 39：周期性快照 —— 比一次「状态指纹」，变了才推。
     *
     * <p>【为什么不能只靠事件】事件有三种丢法（连接被打断、消息被别的实例消费、
     * 消费线程被中断）⇒ 只要状态是「多实例共享的数据库」，
     * 事件流就<b>不保证完整</b> ⇒ 必须有一条「以数据库为准」的兜底通道。</p>
     *
     * <p>指纹只取真正影响界面的字段（状态 + 块数）⇒ 纯读取不产生无谓流量。</p>
     *
     * @return 实际推了几帧快照（0 = 这一轮没有任何连接需要更新）
     */
    int pushSnapshotIfChanged() {
        if (sessions.isEmpty()) {
            return 0;
        }
        List<KnowledgeDocumentVO> documents = loadDocuments();
        if (documents == null) {
            return 0;
        }
        String signature = signature(documents);
        int pushed = 0;
        for (StreamSession session : sessions) {
            if (signature.equals(session.lastSignature)) {
                continue;
            }
            session.lastSignature = signature;
            session.sendSnapshot(documents);
            pushed++;
        }
        return pushed;
    }

    /** 读当前文档列表（失败返回 null ⇒ 跳过这一轮，不打断流）。 */
    private List<KnowledgeDocumentVO> loadDocuments() {
        try {
            return adminService.list(SNAPSHOT_LIMIT);
        } catch (RuntimeException e) {
            log.debug("[knowledge] 读文档列表失败（跳过这一轮快照）：{}", e.getMessage());
            return null;
        }
    }

    /** 状态指纹：只有它变了，界面才会变。 */
    static String signature(List<KnowledgeDocumentVO> documents) {
        StringBuilder sb = new StringBuilder();
        for (KnowledgeDocumentVO document : documents) {
            sb.append(document.docId()).append(':').append(document.status()).append(':')
                    .append(document.blockCount()).append(':').append(document.chunkCount()).append(';');
        }
        return sb.toString();
    }

    /**
     * 一条 SSE 连接的全部状态（emitter + 发送锁 + 关闭标记 + 上次指纹）。
     */
    private final class StreamSession {

        private final SseEmitter emitter;
        /** ★ SseEmitter 非线程安全 ⇒ 每条连接一把锁把 send 串行化。 */
        private final ReentrantLock sendLock = new ReentrantLock();
        private final AtomicBoolean closed = new AtomicBoolean(false);
        /** 上次推过的状态指纹（周期性快照据此判断要不要推）。 */
        private volatile String lastSignature = "";

        private StreamSession(SseEmitter emitter) {
            this.emitter = emitter;
        }

        /** 推一个文档事件（状态变了就推）。 */
        void sendDocument(KnowledgeDocumentVO document) {
            sendRaw(SseEmitter.event().name("document").data(document, MediaType.APPLICATION_JSON));
        }

        /** 推一帧全量快照（并记下指纹）。 */
        void sendSnapshot(List<KnowledgeDocumentVO> documents) {
            if (documents == null) {
                return;
            }
            lastSignature = signature(documents);
            sendRaw(SseEmitter.event().name("snapshot").data(documents, MediaType.APPLICATION_JSON));
        }

        /**
         * 真正发送（持锁）。
         *
         * @return 是否发送成功（false = 连接已断，后续不再发）
         */
        boolean sendRaw(SseEmitter.SseEventBuilder builder) {
            if (closed.get()) {
                return false;
            }
            sendLock.lock();
            try {
                if (closed.get()) {
                    return false;
                }
                emitter.send(builder);
                return true;
            } catch (IOException | IllegalStateException e) {
                // 客户端断开 ⇒ 结束这条流（不抛出去：抛了也没人接）
                closed.set(true);
                emitter.complete();
                return false;
            } finally {
                sendLock.unlock();
            }
        }

        void close() {
            closed.set(true);
        }
    }
}
