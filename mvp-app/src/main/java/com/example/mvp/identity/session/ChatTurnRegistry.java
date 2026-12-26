package com.example.mvp.identity.session;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * ★ 站 42：<b>turn 事件日志 + 续订</b>（业界标准做法）。
 *
 * <h3>★ 为什么需要它（用户诉求）</h3>
 * <p>用户要的是 DeepSeek / ChatGPT 那种体验：<b>生成过程中刷新页面，
 * 回来还是同一个会话，而且接着流式输出</b>。
 * 之前只有「客户端断开 ⇒ 这一轮照样跑完并落库」，但刷新回来只能<b>重新拉历史</b>
 * ⇒ 看到的是「已经跑完的最终答复」，不是「接着流」⇒ 体验上像是卡住了。</p>
 *
 * <h3>★ 业界怎么做的（调研结论）</h3>
 * <ol>
 *   <li><b>SSE 规范原生机制</b>：服务端每帧带 {@code id:}（事件 id 必须是<b>持久、有序的游标</b>，
 *       不是连接内计数器）；客户端断线重连时浏览器自动带 {@code Last-Event-ID} 请求头；
 *       服务端<b>按 id 重放</b>之后的帧。
 *       （WHATWG HTML §server-sent-events；MDN「Using server-sent events」）</li>
 *   <li><b>会话即事件日志</b>：DeepSeek Harness 把一次会话实现成<b>一条只追加、永不改写的事件日志</b>，
 *       {@code turn/start → turn/end} 逐帧追加；<b>resume 就是同一条流的继续追加</b>。
 *       （DeepSeekHarness 实战系列 09）</li>
 *   <li><b>先订阅、再重放</b>：重连时服务端要<b>先挂上订阅</b>再重放历史，
 *       并按序号去重 —— 否则「重放期间新产生的那几帧」会丢。</li>
 *   <li><b>非 200 会永久终止</b> EventSource（204 = 主动停止，其它非 200 静默停止）
 *       ⇒ 瞬时故障要返回 200 + {@code retry:} + 干净关闭，别用 5xx 甩给浏览器。</li>
 * </ol>
 *
 * <h3>★ 本实现</h3>
 * <p>一个 <b>turn = 一轮问答 = 一条只追加的事件日志</b>：
 * 每帧带递增 {@code seq}（就是 SSE 的 {@code id}）。
 * 刷新后前端拿 {@code (turnId, lastSeq)} 回来续订 ⇒ 服务端<b>重放 seq 之后</b>的帧并接上实时推送。</p>
 *
 * <h3>⚠️ 边界</h3>
 * <ul>
 *   <li><b>进程内</b>：多实例部署时每个进程各存各的 ⇒ 续订必须回到<b>当初那个实例</b>
 *       （要跨实例就得把日志放进 Redis Stream / DB —— 接口留在这里，替换实现即可）。</li>
 *   <li><b>保留期</b>：turn 结束后仍保留 {@link #RETENTION}（默认 5 分钟），
 *       让「刷新回来晚了一点」也能重放最后的 done 帧；超期清理。</li>
 *   <li><b>日志上限</b>：单 turn 最多留 {@link #MAX_FRAMES} 帧（防长回答把内存吃满）。</li>
 * </ul>
 */
@Component
public class ChatTurnRegistry {

    private static final Logger log = LoggerFactory.getLogger(ChatTurnRegistry.class);

    /** turn 结束后的保留时长（毫秒）—— 够「刷新回来晚一点」重放最后的 done 帧。 */
    private static final long RETENTION = Duration.ofMinutes(5).toMillis();

    /** 单个 turn 最多保留多少帧（长回答不至于把内存吃满）。 */
    private static final int MAX_FRAMES = 4096;

    /**
     * ★ 站 45：同一轮最多允许几个订阅者（= 几个标签页/几次刷新在盯着它）。
     *
     * <p>【为什么要上限】正常情况下死订阅者会被「推帧失败即退订」清掉（见 {@link #send}），
     * 所以这个上限只针对【极端情况】：脚本狂刷、或连接迟迟没被察觉。
     * 超出 ⇒ <b>拒绝新的续订</b>（前端收到 error 帧 ⇒ 回退到「拉历史」）
     * ⇒ 宁可少一个实时视图，也不要把这一轮的推送拖成 O(N)。</p>
     */
    private static final int MAX_SUBSCRIBERS = 32;

    /** 活着的 turn（按 turnId 索引）。 */
    private final Map<String, Turn> turns = new ConcurrentHashMap<>();

    /**
     * ★ 站 43：每个用户【当前进行中】的那一轮（userId → turnId）。
     *
     * <p>【为什么需要】会话号与 turn 记账都是「收到第一帧之后」才有的 ⇒
     * 模型慢（本地 qwen3:8b 首 token 要 5~10 秒）时，用户在第一帧到达前就刷新页面
     * ⇒ 前端手里没有任何凭据 ⇒ 只能回空页面（实测：等 5~6 秒再刷新就对了）。</p>
     *
     * <p>⇒ 而 turn 是<b>请求进来时就建好</b>的（早于第一帧）⇒
     * 前端刷新后可以直接问后端「我这一轮还在跑吗」⇒ 拿到 turnId + sessionId
     * ⇒ 从头续订（重放全部帧）⇒ 用户看到的是「从头接着打字」。</p>
     */
    private final Map<String, String> activeTurnsByUser = new ConcurrentHashMap<>();

    /**
     * 创建一个 turn（= 一条新的事件日志）。
     *
     * @param userId    归属用户
     * @param sessionId 会话号
     * @return turnId
     */
    public String openTurn(String userId, String sessionId) {
        String turnId = "turn-" + java.util.UUID.randomUUID();
        Turn turn = new Turn(turnId, userId, sessionId);
        turns.put(turnId, turn);
        // ★ 站 43：登记「这个用户当前在跑哪一轮」（刷新后来问）
        activeTurnsByUser.put(userId, turnId);
        pruneExpired();
        log.debug("[turn] 开启 turnId={} sessionId={}", turnId, sessionId);
        return turnId;
    }

    /** 取一个 turn（不存在返回 null）。 */
    public Turn turn(String turnId) {
        return turns.get(turnId);
    }

    /** 结束并落定一个 turn（保留一段时间供晚到的续订重放）。 */
    public void completeTurn(String turnId, String reply) {
        Turn turn = turns.get(turnId);
        if (turn == null) {
            return;
        }
        turn.done = true;
        turn.reply = reply;
        turn.lastActiveAt = System.currentTimeMillis();
        // ★ 这一轮结束了 ⇒ 撤下「进行中」的登记（但 turn 本体还留着，供晚到的续订重放）
        activeTurnsByUser.remove(turn.userId(), turnId);
        // ★ 这一轮结束了 ⇒ 收掉所有还挂着的连接（前端收到 done 帧就该结束这一轮）
        for (Subscriber subscriber : turn.subscribers) {
            try {
                subscriber.emitter.complete();
            } catch (RuntimeException ignored) {
                // 连接早就断了（刷新/关页）⇒ 忽略
            }
        }
        // ★ 站 45：已完成的 turn 不该再挂着一堆连接（狂点刷新会堆很多）⇒ 清空
        turn.subscribers.clear();
    }

    /**
     * ★ 续订：<b>先订阅、再重放</b>。
     *
     * <p>顺序很重要（业界的坑）：先重放再订阅 ⇒ 重放期间新产生的帧会丢；
     * 先订阅再重放 ⇒ 可能重复发 ⇒ 所以每个订阅者记着自己的 {@code lastSeq}，
     * 重放与实时推送都按它过滤 ⇒ 不重不漏。</p>
     *
     * @param turn      目标 turn
     * @param emitter   新的 SSE 连接
     * @param lastSeq   客户端已经收到的最大 seq（0 = 从头）
     * @param flusher   该连接的 flush（逐帧 flush 才有打字机效果，站 16）
     * @param onFinish  重放完成后的回调（用于收尾）
     */
    public List<Long> subscribe(Turn turn, SseEmitter emitter, long lastSeq, Runnable flusher, Runnable onFinish) {
        // ★ 站 45：订阅者有上限（狂点刷新的硬保险）
        if (turn.subscribers.size() >= MAX_SUBSCRIBERS) {
            log.warn("[turn] 订阅者已达上限（{}），拒绝本次续订 turnId={}", MAX_SUBSCRIBERS, turn.turnId);
            onFinish.run();
            return List.of();
        }
        Subscriber subscriber = new Subscriber(emitter, Math.max(0L, lastSeq), flusher);
        turn.subscribers.add(subscriber);
        try {
            // ② 重放：只补它没收到的那几帧
            List<Frame> replay;
            boolean finished;
            synchronized (turn) {
                replay = new ArrayList<>();
                for (Frame frame : turn.frames) {
                    if (frame.seq() > subscriber.lastSeq) {
                        replay.add(frame);
                    }
                }
                finished = turn.done;
            }
            List<Long> replayed = new ArrayList<>();
            for (Frame frame : replay) {
                if (!send(turn, subscriber, frame)) {
                    break;
                }
                replayed.add(frame.seq());
            }
            if (finished) {
                // 这一轮已经跑完了 ⇒ 收尾（前端据此显示最终答复）
                onFinish.run();
            }
            return replayed;
        } catch (RuntimeException e) {
            log.warn("[turn] 续订失败 turnId={}: {}", turn.turnId, e.getMessage());
            onFinish.run();
            return List.of();
        }
    }

    /**
     * 往 turn 的事件日志里追加一帧，并推给所有订阅者。
     *
     * @return 分配到的 seq
     */
    public long publish(Turn turn, String eventName, Object payload) {
        Frame frame;
        synchronized (turn) {
            long seq = turn.nextSeq++;
            frame = new Frame(seq, eventName, payload);
            turn.frames.add(frame);
            if (turn.frames.size() > MAX_FRAMES) {
                turn.frames.remove(0);
            }
            turn.lastActiveAt = System.currentTimeMillis();
        }
        for (Subscriber subscriber : turn.subscribers) {
            send(turn, subscriber, frame);
        }
        return frame.seq();
    }

    /** 推一帧（带 SSE 的 {@code id:}）给某个订阅者。 */
    private boolean send(Turn turn, Subscriber subscriber, Frame frame) {
        if (frame.seq() <= subscriber.lastSeq) {
            return true; // 已发过（去重）
        }
        try {
            subscriber.emitter.send(SseEmitter.event()
                    .id(String.valueOf(frame.seq()))
                    .name(frame.eventName())
                    .data(frame.payload()));
            subscriber.lastSeq = frame.seq();
            // ★ 逐帧 flush —— 没有它，数据会卡在容器的响应缓冲里（站 16 实测：打字机效果消失）
            if (subscriber.flusher != null) {
                subscriber.flusher.run();
            }
            return true;
        } catch (IOException | IllegalStateException e) {
            // ★★ 站 45/46：客户端走了 ⇒ **立刻退订**。
            //   【为什么必须退订】用户狂点刷新 ⇒ 每次刷新都新建一条续订连接
            //   ⇒ 旧连接全成了【死订阅者】。不退订的话：
            //     · 每一帧都要对着 N-1 个死连接发一次（每次都抛异常）⇒ O(N) 的无效工作；
            //     · 刷新得越多越慢 ⇒ 变成「自己把服务打慢」的坑。
            //   ★ 正常的断开路径【不走这里】—— 浏览器一刷新，容器立刻断开连接 ⇒
            //     Spring 触发 emitter 的 onError/onCompletion ⇒ controller 调 detach（站 46）
            //     ⇒ 这里只是【兜底】（连接半死、但回调还没到的边缘情况）。
            //   ★ 所以这里【不逐帧打日志】：否则狂刷时控制台会被刷屏
            //     （实测见过 seq=287~291 连着报「推送失败」，每帧一条）。
            turn.subscribers.remove(subscriber);
            return false;
        }
    }

    /**
     * ★ 站 43：这个用户【当前进行中】的那一轮（没有就返回 null）。
     *
     * <p>前端刷新后用它回答「我刚才那一轮还在跑吗」——
     * 答「在」⇒ 拿 turnId 去续订 ⇒ 接着流。</p>
     */
    public Turn activeTurnFor(String userId) {
        String turnId = activeTurnsByUser.get(userId);
        if (turnId == null) {
            return null;
        }
        Turn turn = turns.get(turnId);
        if (turn == null || turn.done) {
            return null;
        }
        return turn;
    }

    /**
     * ★ 站 46：<b>连接断开的立刻退订</b>（浏览器一刷新，容器就断了 ⇒ 立刻退订）。
     *
     * <p>【为什么不能只靠「推帧失败才退订」】那样要等<b>下一帧</b>才发现连接已死
     * ⇒ 狂点刷新时，每一帧都要先撞一遍那些旧连接（⇒ 日志刷屏 + 无效工作）。
     * 改成「连接一断就退订」⇒ 死连接在下一帧到来之前就已经不在名单里了。</p>
     *
     * @param turn    这一轮
     * @param emitter 断开的连接
     */
    public void detach(Turn turn, SseEmitter emitter) {
        boolean removed = turn.subscribers.removeIf(s -> s.emitter == emitter);
        if (removed) {
            log.info("[turn] 订阅者断开，已退订 turnId={}（剩余订阅者 {}）", turn.turnId, turn.subscribers.size());
        }
    }

    /** 某个 turn 是否还在跑（未完成）。 */
    public boolean isRunning(String turnId) {
        Turn turn = turns.get(turnId);
        return turn != null && !turn.done;
    }

    /** 清理过期 turn（结束超过保留期）。 */
    private void pruneExpired() {
        long now = System.currentTimeMillis();
        turns.entrySet().removeIf(entry -> {
            Turn turn = entry.getValue();
            if (!turn.done) {
                return false;
            }
            boolean expired = now - turn.lastActiveAt > RETENTION;
            if (expired) {
                log.debug("[turn] 清理过期 turn turnId={}", turn.turnId);
            }
            return expired;
        });
    }

    /** 当前保留的 turn 数（观测用）。 */
    public int size() {
        return turns.size();
    }

    /** 某个 turn 当前挂了几个订阅者（观测用：狂点刷新会让它涨，退订后回落）。 */
    public int subscriberCount(String turnId) {
        Turn turn = turns.get(turnId);
        return turn == null ? 0 : turn.subscribers.size();
    }

    /**
     * 一轮问答的事件日志（<b>只追加</b>）。
     */
    public static final class Turn {
        private final String turnId;
        private final String userId;
        private final String sessionId;
        /** 只追加的事件日志（seq 递增）。 */
        private final List<Frame> frames = new ArrayList<>();
        /** 当前订阅者（可能多个标签页同时续订同一个 turn）。 */
        private final Set<Subscriber> subscribers = new CopyOnWriteArraySet<>();
        private long nextSeq = 1;
        private volatile boolean done;
        private volatile String reply;
        private volatile long lastActiveAt = System.currentTimeMillis();

        Turn(String turnId, String userId, String sessionId) {
            this.turnId = turnId;
            this.userId = userId;
            this.sessionId = sessionId;
        }

        public String turnId() {
            return turnId;
        }

        public String userId() {
            return userId;
        }

        public String sessionId() {
            return sessionId;
        }

        public boolean done() {
            return done;
        }

        public String reply() {
            return reply;
        }

        /** 已产生的帧数（观测用）。 */
        public int frameCount() {
            return frames.size();
        }

        /** 某游标之后的帧（测试与排障用）。 */
        public List<Frame> framesSince(long seq) {
            synchronized (this) {
                List<Frame> out = new ArrayList<>();
                for (Frame frame : frames) {
                    if (frame.seq() > seq) {
                        out.add(frame);
                    }
                }
                return out;
            }
        }
    }

    /** 一帧（seq 就是 SSE 的 id）。 */
    public record Frame(long seq, String eventName, Object payload) {
    }

    /** 一个订阅者（一个标签页一条连接）。 */
    private static final class Subscriber {
        private final SseEmitter emitter;
        private volatile long lastSeq;
        /** 该连接的 flush（逐帧 flush ⇒ 打字机效果）。 */
        private final Runnable flusher;

        Subscriber(SseEmitter emitter, long lastSeq, Runnable flusher) {
            this.emitter = emitter;
            this.lastSeq = lastSeq;
            this.flusher = flusher;
        }
    }
}
