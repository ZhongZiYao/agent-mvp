package com.example.mvp.service.chatlog;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 进程内实现 —— <b>默认</b>（不依赖数据库）。
 *
 * <p><b>⚠️ 重启不保留</b>。生产要按
 * {@code mvp.chat-log.store=jdbc} 切到 {@link MybatisChatMessageStore}。</p>
 *
 * <p>本实现存在的意义与 customer_work 一致：
 * <b>让「没有数据库也能跑」这条便利成立</b>，而单测与本地默认都走它。</p>
 */
public class InMemoryChatMessageStore implements ChatMessageStore {

    /** sessionId → 该会话的消息（按追加顺序）。 */
    private final Map<String, List<ChatMessage>> bySession = new ConcurrentHashMap<>();

    /** messageId → 消息（精确查）。 */
    private final Map<String, ChatMessage> byMessageId = new ConcurrentHashMap<>();

    /** 模拟自增主键 —— 语义与数据库一致（单调递增）。 */
    private final AtomicLong idGenerator = new AtomicLong(0);

    @Override
    public ChatMessage append(ChatMessage message) {
        ChatMessage stored = message.withId(idGenerator.incrementAndGet());
        bySession.computeIfAbsent(stored.sessionId(), k -> new ArrayList<>()).add(stored);
        byMessageId.put(stored.messageId(), stored);
        return stored;
    }

    @Override
    public Optional<ChatMessage> findByMessageId(String messageId) {
        if (messageId == null || messageId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(byMessageId.get(messageId));
    }

    @Override
    public List<ChatMessage> findBySession(String sessionId, Long beforeId, int limit) {
        List<ChatMessage> all = bySession.get(sessionId);
        if (all == null || all.isEmpty()) {
            return List.of();
        }
        int cap = limit <= 0 ? 50 : Math.min(limit, 200);

        // 游标：只取 id < beforeId 的；null 表示取最新一页。
        // 内存实现里直接过滤 + 排序，数据库版用 WHERE id < ? ORDER BY id DESC LIMIT ?。
        List<ChatMessage> page = new ArrayList<>();
        synchronized (all) {
            for (int i = all.size() - 1; i >= 0 && page.size() < cap; i--) {
                ChatMessage m = all.get(i);
                if (beforeId != null && m.id() != null && m.id() >= beforeId) {
                    continue;
                }
                page.add(m);
            }
        }
        // 返回按 id 升序（便于直接渲染成时间顺序）
        page.sort(Comparator.comparing(ChatMessage::id));
        return List.copyOf(page);
    }

    @Override
    public boolean existsUserMessage(String sessionId, String userId) {
        if (sessionId == null || userId == null) {
            return false;
        }
        List<ChatMessage> all = bySession.get(sessionId);
        if (all == null) {
            return false;
        }
        synchronized (all) {
            return all.stream().anyMatch(m -> userId.equals(m.userId()));
        }
    }

    @Override
    public long countBySession(String sessionId) {
        List<ChatMessage> all = bySession.get(sessionId);
        if (all == null) {
            return 0L;
        }
        synchronized (all) {
            return all.size();
        }
    }
}
