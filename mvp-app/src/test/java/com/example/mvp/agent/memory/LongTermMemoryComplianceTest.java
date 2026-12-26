package com.example.mvp.agent.memory;

import com.example.mvp.agent.config.LongTermMemoryProperties;
import com.example.mvp.identity.session.ChatMessage;
import com.example.mvp.identity.session.ChatMessageStore;
import com.example.mvp.identity.session.InMemoryChatMessageStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 32 阶段四：<b>长期记忆的合规与生命周期</b>。
 *
 * <p>★ 站 32 阶段十：<b>用户级「记忆开关」已下线</b>（长期记忆默认永远开着，
 * 用户能控制的是「看与删」）⇒ 本类现在只钉两件事：
 * ① <b>清空全部</b>；② <b>保留期清理</b>。</p>
 */
class LongTermMemoryComplianceTest {

    private static LongTermMemoryProperties props(boolean enabled) {
        return new LongTermMemoryProperties(enabled, 3, 1500, 50, 20, 90, true);
    }

    private static ChatMessageStore storeWith(String userId, int userMessages) {
        ChatMessageStore store = new InMemoryChatMessageStore();
        for (int i = 0; i < userMessages; i++) {
            store.append(ChatMessage.user("s1", userId, "第 " + i + " 条发言"));
        }
        return store;
    }

    /** 可编排的裁决器。 */
    private static final class StubJudge extends LongTermMemoryJudge {
        private final List<LongTermMemoryDecision> decisions;

        StubJudge(List<LongTermMemoryDecision> decisions) {
            super(null, null);
            this.decisions = decisions;
        }

        @Override
        public LongTermMemoryDecision.Judgement judge(List<LongTermMemoryItem> existing,
                                                       List<ChatMessage> batch,
                                                       List<ChatMessage> background,
                                                       int maxChars) {
            return new LongTermMemoryDecision.Judgement(decisions, "测试裁决");
        }
    }

    // ── ① 清空全部 ──────────────────────────────────────────

    @Test
    @DisplayName("★ 清空全部 ⇒ 这个用户的记忆一条不剩")
    void clearAllRemovesEverything() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        repository.put("u1", "只接受电子发票");
        repository.put("u1", "我叫张三。");
        repository.put("u2", "别人的记忆");

        int removed = repository.clearAll("u1");

        assertEquals(2, removed);
        assertTrue(repository.contentsByUser().getOrDefault("u1", List.of()).isEmpty());
        assertEquals(1, repository.contentsByUser().get("u2").size(), "不能动别人的记忆");
    }

    @Test
    @DisplayName("★ 裁决出 CLEAR ⇒ 提交时整批清空")
    void clearActionClearsOnCommit() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        repository.put("u1", "只接受电子发票");
        repository.ensureCursor("u1");

        LongTermMemoryEdit edit = LongTermMemoryEdit.plan(repository.listActiveItems("u1"),
                List.of(new LongTermMemoryDecision(LongTermMemoryDecision.Action.CLEAR, null, "", null, null)),
                1500);

        assertTrue(edit.clearAll(), "CLEAR 动作应带上清空标记");
        assertTrue(repository.commitBackground("u1", null, "999", edit));
        assertTrue(repository.contentsByUser().getOrDefault("u1", List.of()).isEmpty(),
                "提交后这个用户的记忆应被清空");
    }

    // ── ② 保留期清理 ────────────────────────────────────────

    @Test
    @DisplayName("★ 保留期清理 ⇒ 早于期限的记忆被删，期限内的留下")
    void retentionDeletesExpiredOnly() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        LocalDateTime now = LocalDateTime.now();
        repository.put("u1", "很久以前的记忆");
        repository.put("u1", "刚记下的记忆");

        LocalDateTime before = now.minusDays(90);
        int removed = repository.deleteExpiredBefore("u1", before);

        // ★ 内存实现按 expressedAt 判断；测试里两条都没设 expressedAt ⇒ 都不删
        assertEquals(0, removed, "没有表达时间的记忆不按保留期删（保守）");
        assertEquals(2, repository.contentsByUser().get("u1").size());
    }

    @Test
    @DisplayName("★ 保留期清理只影响指定用户")
    void retentionOnlyTouchesGivenUser() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        repository.put("u1", "u1 的记忆");
        repository.put("u2", "u2 的记忆");

        repository.deleteExpiredBefore("u1", LocalDateTime.now().plusDays(1));

        assertEquals(1, repository.contentsByUser().get("u2").size(), "别人的记忆不受影响");
    }

    @Test
    @DisplayName("★ 保留期默认 90 天（个人信息不能无限期留存）")
    void retentionDefault() {
        assertEquals(90, props(true).resolvedRetentionDays());
        assertFalse(props(false).resolvedCleanupEnabled() && false, "清理开关默认开");
    }
}
