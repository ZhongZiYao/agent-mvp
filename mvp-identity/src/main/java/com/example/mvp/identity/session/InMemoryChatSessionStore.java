package com.example.mvp.identity.session;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 进程内实现 —— <b>默认</b>（不依赖数据库）。
 *
 * <p>存在的意义与 {@link InMemoryChatMessageStore} 一致：
 * 让「没有数据库也能跑」这条便利成立，而单测与本地默认都走它。</p>
 *
 * <p>⚠️ <b>重启不保留</b>；生产按 {@code mvp.chat-log.store=jdbc} 切到
 * {@link MybatisChatSessionStore}。</p>
 */
public class InMemoryChatSessionStore implements ChatSessionStore {

    /** sessionId → 会话。 */
    private final Map<String, ChatSession> bySessionId = new ConcurrentHashMap<>();

    @Override
    public Optional<ChatSession> find(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return Optional.empty();
        }
        return Optional.ofNullable(bySessionId.get(sessionId));
    }

    @Override
    public ChatSession save(ChatSession session) {
        if (session == null || session.sessionId() == null || session.sessionId().isBlank()) {
            throw new IllegalArgumentException("会话号为空，无法保存会话");
        }
        // 幂等：已存在则保留原 userId（归属不可被后来的写入改掉）
        ChatSession existing = bySessionId.get(session.sessionId());
        ChatSession toSave = existing == null
                ? session
                : new ChatSession(session.sessionId(),
                        // ⚠️ 归属以先到者为准 —— 不允许「换个 userId 把别人的会话认领过来」
                        existing.userId(),
                        session.title() == null || session.title().isBlank()
                                ? existing.title() : session.title(),
                        session.channel() == null ? existing.channel() : session.channel(),
                        session.status() == null ? existing.status() : session.status(),
                        session.agentName() == null ? existing.agentName() : session.agentName(),
                        existing.createdAtMs(),
                        Instant.now().toEpochMilli());
        bySessionId.put(toSave.sessionId(), toSave);
        return toSave;
    }

    @Override
    public List<ChatSession> listByUser(String userId, int limit) {
        if (userId == null || userId.isBlank()) {
            return List.of();
        }
        int cap = limit <= 0 ? 20 : Math.min(limit, 200);
        List<ChatSession> out = new ArrayList<>();
        for (ChatSession session : bySessionId.values()) {
            if (userId.equals(session.userId()) && !session.isClosed()) {
                out.add(session);
            }
        }
        out.sort(Comparator.comparing(
                ChatSession::updatedAtMs, Comparator.nullsLast(Comparator.reverseOrder())));
        return out.size() > cap ? List.copyOf(out.subList(0, cap)) : List.copyOf(out);
    }

    @Override
    public void touch(String sessionId) {
        ChatSession existing = sessionId == null ? null : bySessionId.get(sessionId);
        if (existing == null) {
            return;
        }
        bySessionId.put(sessionId, new ChatSession(existing.sessionId(), existing.userId(),
                existing.title(), existing.channel(), existing.status(), existing.agentName(),
                existing.createdAtMs(), Instant.now().toEpochMilli()));
    }

    @Override
    public boolean close(String sessionId, String userId) {
        ChatSession existing = sessionId == null ? null : bySessionId.get(sessionId);
        if (existing == null || userId == null || !userId.equals(existing.userId())) {
            return false;
        }
        bySessionId.put(sessionId, existing.closed());
        return true;
    }
}
