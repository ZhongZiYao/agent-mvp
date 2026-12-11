package com.example.mvp.memory;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 进程内实现 —— <b>默认</b>（不依赖数据库）。
 *
 * <p>⚠️ 重启不保留。生产要按 {@code mvp.chat-log.store=jdbc} 切到
 * {@link MybatisLongTermMemoryRepository}。</p>
 *
 * <p>本实现存在的意义与其它 Store 一致：<b>让「没有数据库也能跑」这条便利成立</b>。</p>
 */
public class InMemoryLongTermMemoryRepository implements LongTermMemoryRepository {

    /** userId → 该用户的有效记忆（按写入顺序）。 */
    private final Map<String, List<LongTermMemoryItem>> byUser = new ConcurrentHashMap<>();

    /** userId → 游标（最后一个已学消息 id）。 */
    private final Map<String, String> cursors = new ConcurrentHashMap<>();

    /** userId → 游标行是否存在（区分「没有游标」与「游标值为空」）。 */
    private final Map<String, Boolean> cursorRows = new ConcurrentHashMap<>();

    /** userId → 记忆开关。 */
    private final Map<String, LongTermMemoryConsent> consents = new ConcurrentHashMap<>();

    private final AtomicLong idGenerator = new AtomicLong(0);

    @Override
    public List<LongTermMemoryItem> listActiveItems(String userId) {
        List<LongTermMemoryItem> items = byUser.get(userId);
        if (items == null) {
            return List.of();
        }
        synchronized (items) {
            return List.copyOf(items);
        }
    }

    @Override
    public LongTermMemoryCursor loadCursor(String userId) {
        // ★ 「行不存在」与「行存在但值为空」要分开：
        //   前者 = 入口建游标失败了 ⇒ 调用方要放弃学习；
        //   后者 = 第一次学习的正常状态。
        if (!cursorRows.containsKey(userId)) {
            return null;
        }
        return new LongTermMemoryCursor(userId, cursors.get(userId));
    }

    @Override
    public LongTermMemoryConsent loadConsent(String userId) {
        return consents.get(userId);
    }

    @Override
    public void saveConsent(String userId, boolean enabled) {
        consents.put(userId, new LongTermMemoryConsent(userId, enabled, java.time.LocalDateTime.now()));
    }

    @Override
    public int clearAll(String userId) {
        List<LongTermMemoryItem> items = byUser.get(userId);
        if (items == null) {
            return 0;
        }
        synchronized (items) {
            int size = items.size();
            items.clear();
            return size;
        }
    }

    @Override
    public int clearAllAndAdvanceCursor(String userId, String nextCursor) {
        // ★ 同一临界区：清空与推进游标之间不能挤进一个抽取批次
        synchronized (this) {
            int removed = clearAll(userId);
            if (nextCursor != null) {
                // 游标行【保留】（删掉会让下次学习从头重来 ⇒ 历史被重学一遍）
                cursorRows.put(userId, Boolean.TRUE);
                cursors.put(userId, nextCursor);
            }
            return removed;
        }
    }

    @Override
    public int deleteExpiredBefore(String userId, java.time.LocalDateTime before) {
        List<LongTermMemoryItem> items = byUser.get(userId);
        if (items == null || before == null) {
            return 0;
        }
        synchronized (items) {
            int size = items.size();
            items.removeIf(item -> item.expressedAt() != null && item.expressedAt().isBefore(before));
            return size - items.size();
        }
    }

    @Override
    public void ensureCursor(String userId) {
        cursorRows.putIfAbsent(userId, Boolean.TRUE);
    }

    @Override
    public int commitNow(String userId, LongTermMemoryEdit edit) {
        List<LongTermMemoryItem> items = byUser.computeIfAbsent(userId, k -> new ArrayList<>());
        int touched = 0;
        synchronized (items) {
            if (edit.clearAll()) {
                touched = items.size();
                items.clear();
                return touched;
            }
            for (String id : edit.deleteIds()) {
                if (items.removeIf(item -> id.equals(item.id()))) {
                    touched++;
                }
            }
            for (LongTermMemoryEdit.Update update : edit.updates()) {
                for (int i = 0; i < items.size(); i++) {
                    if (update.id().equals(items.get(i).id())) {
                        // ★ 站 32 阶段九：这条路径只有工具在用 ⇒ 来源类型标 FLUSH（模型主动落盘）
                        items.set(i, new LongTermMemoryItem(update.id(), update.content(),
                                LongTermMemoryItem.SOURCE_FLUSH,
                                update.sourceMessageId(), update.expressedAt()));
                        touched++;
                        break;
                    }
                }
            }
            for (LongTermMemoryEdit.Addition addition : edit.additions()) {
                items.add(new LongTermMemoryItem(String.valueOf(idGenerator.incrementAndGet()),
                        addition.content(), LongTermMemoryItem.SOURCE_FLUSH,
                        addition.sourceMessageId(), addition.expressedAt()));
                touched++;
            }
        }
        return touched;
    }

    @Override
    public boolean commitBackground(String userId, String expectedCursor, String nextCursor,
                                    LongTermMemoryEdit edit) {
        // ★ CAS：游标必须还是我读到的那个值。
        //   「还没有游标值」用 null 表示：
        //   第一次学习时游标行已由 ensureCursor 建好、但值为 null
        //   ⇒ expected == current == null ⇒ CAS 通过。
        String current = cursors.get(userId);
        if (expectedCursor == null) {
            if (current != null) {
                return false;
            }
        } else if (!expectedCursor.equals(current)) {
            return false;
        }
        // ★ 推进游标
        cursorRows.put(userId, Boolean.TRUE);
        cursors.put(userId, nextCursor);
        // ★ 应用编辑
        List<LongTermMemoryItem> items = byUser.computeIfAbsent(userId, k -> new ArrayList<>());
        if (edit.clearAll()) {
            // ★ 用户明确要求清空全部 ⇒ 这一批的其他改动一律作废
            synchronized (items) {
                items.clear();
            }
            return true;
        }
        synchronized (items) {
            for (String id : edit.deleteIds()) {
                items.removeIf(item -> id.equals(item.id()));
            }
            for (LongTermMemoryEdit.Update update : edit.updates()) {
                for (int i = 0; i < items.size(); i++) {
                    if (update.id().equals(items.get(i).id())) {
                        items.set(i, new LongTermMemoryItem(update.id(), update.content(),
                                LongTermMemoryItem.SOURCE_BACKGROUND,
                                update.sourceMessageId(), update.expressedAt()));
                        break;
                    }
                }
            }
            for (LongTermMemoryEdit.Addition addition : edit.additions()) {
                items.add(new LongTermMemoryItem(String.valueOf(idGenerator.incrementAndGet()),
                        addition.content(), LongTermMemoryItem.SOURCE_BACKGROUND,
                        addition.sourceMessageId(), addition.expressedAt()));
            }
        }
        return true;
    }

    @Override
    public boolean invalidate(String userId, String id) {
        List<LongTermMemoryItem> items = byUser.get(userId);
        if (items == null || id == null) {
            return false;
        }
        synchronized (items) {
            return items.removeIf(item -> id.equals(item.id()));
        }
    }

    /** 测试用：直接塞一条记忆。 */
    public void put(String userId, String content) {
        List<LongTermMemoryItem> items = byUser.computeIfAbsent(userId, k -> new ArrayList<>());
        synchronized (items) {
            items.add(new LongTermMemoryItem(String.valueOf(idGenerator.incrementAndGet()), content,
                    LongTermMemoryItem.SOURCE_BACKGROUND, null, null));
        }
    }

    /**
     * 测试用：塞一条<b>带来源消息号</b>的记忆。
     *
     * <p>★ 站 32 阶段九：这是「工具已经处理过某条消息」的<b>数据形状</b> ——
     * 后台裁决靠 {@code source_message_id} 判断「这条消息不用再抽了」。</p>
     */
    public void putWithSource(String userId, String content, String sourceMessageId) {
        List<LongTermMemoryItem> items = byUser.computeIfAbsent(userId, k -> new ArrayList<>());
        synchronized (items) {
            items.add(new LongTermMemoryItem(String.valueOf(idGenerator.incrementAndGet()), content,
                    LongTermMemoryItem.SOURCE_FLUSH, sourceMessageId, java.time.LocalDateTime.now()));
        }
    }

    /** 测试用：当前全部有效记忆（按内容）。 */
    public Map<String, List<String>> contentsByUser() {
        Map<String, List<String>> view = new LinkedHashMap<>();
        byUser.forEach((user, items) -> {
            synchronized (items) {
                view.put(user, items.stream().map(LongTermMemoryItem::content).toList());
            }
        });
        return view;
    }
}
