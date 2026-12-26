package com.example.mvp.identity.session;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 进程内实现 —— <b>默认</b>（不依赖数据库）。
 *
 * <p>与 {@link InMemoryChatSessionStore} 同形：让「没有数据库也能跑」成立。</p>
 */
public class InMemoryChatCompactionStore implements ChatCompactionStore {

    /** sessionId → 留痕列表（按时间正序）。 */
    private final Map<String, List<ChatCompaction>> bySession = new ConcurrentHashMap<>();

    @Override
    public void record(ChatCompaction compaction) {
        if (compaction == null || compaction.sessionId() == null) {
            return;
        }
        bySession.computeIfAbsent(compaction.sessionId(), k -> new ArrayList<>()).add(compaction);
    }

    @Override
    public Optional<ChatCompaction> latest(String sessionId, String userId) {
        List<ChatCompaction> all = bySession.get(sessionId);
        if (all == null || all.isEmpty()) {
            return Optional.empty();
        }
        return all.stream()
                .filter(c -> userId == null || userId.equals(c.userId()))
                .max(Comparator.comparing(ChatCompaction::createdAtMs,
                        Comparator.nullsLast(Comparator.naturalOrder())));
    }

    @Override
    public List<ChatCompaction> listBySession(String sessionId, String userId, int limit) {
        List<ChatCompaction> all = bySession.get(sessionId);
        if (all == null) {
            return List.of();
        }
        int cap = limit <= 0 ? 20 : Math.min(limit, 200);
        List<ChatCompaction> out = new ArrayList<>();
        synchronized (all) {
            for (int i = all.size() - 1; i >= 0 && out.size() < cap; i--) {
                ChatCompaction c = all.get(i);
                if (userId == null || userId.equals(c.userId())) {
                    out.add(c);
                }
            }
        }
        return List.copyOf(out);
    }

    @Override
    public int countBySession(String sessionId) {
        List<ChatCompaction> all = bySession.get(sessionId);
        return all == null ? 0 : all.size();
    }
}
