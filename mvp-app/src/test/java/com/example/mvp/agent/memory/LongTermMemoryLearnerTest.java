package com.example.mvp.agent.memory;

import com.example.mvp.agent.config.LongTermMemoryProperties;
import com.example.mvp.identity.session.ChatMessage;
import com.example.mvp.identity.session.ChatMessageStore;
import com.example.mvp.identity.session.InMemoryChatMessageStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 32 阶段二：<b>学习器</b>（五道写入门禁 + 增量游标 + CAS 提交）。
 *
 * <p>裁决器用假的 ⇒ 不联网、不烧 token。</p>
 */
class LongTermMemoryLearnerTest {

    /** 可编排的裁决器。 */
    private static final class StubJudge extends LongTermMemoryJudge {
        private final List<LongTermMemoryDecision> decisions;
        private RuntimeException failure;
        /** 裁决期间要干的副作用（用来模拟「读完之后、提交之前别人抢先了」）。 */
        private Runnable onJudge;

        StubJudge(List<LongTermMemoryDecision> decisions) {
            super(null, null);
            this.decisions = decisions;
        }

        @Override
        public LongTermMemoryDecision.Judgement judge(List<LongTermMemoryItem> existing,
                                                       List<ChatMessage> batch,
                                                       List<ChatMessage> background,
                                                       int maxChars) {
            if (failure != null) {
                throw failure;
            }
            if (onJudge != null) {
                onJudge.run();
            }
            return new LongTermMemoryDecision.Judgement(decisions, "测试裁决");
        }
    }

    private static LongTermMemoryDecision add(String content) {
        return new LongTermMemoryDecision(LongTermMemoryDecision.Action.ADD, null, content,
                null, LocalDateTime.now());
    }

    private static LongTermMemoryProperties props(boolean enabled, int minTurns, int maxChars) {
        return new LongTermMemoryProperties(enabled, minTurns, maxChars, 50, 20, 90, true);
    }

    /** 造一个「已说了 n 条用户消息」的场景。 */
    private static ChatMessageStore storeWith(String userId, int userMessages) {
        ChatMessageStore store = new InMemoryChatMessageStore();
        for (int i = 0; i < userMessages; i++) {
            store.append(ChatMessage.user("s1", userId, "第 " + i + " 条发言"));
        }
        return store;
    }

    private static LongTermMemoryLearner learner(LongTermMemoryRepository repository,
                                                  ChatMessageStore messageStore,
                                                  StubJudge judge,
                                                  LongTermMemoryProperties properties) {
        return new LongTermMemoryLearner(repository, messageStore, judge,
                new LongTermMemoryLock(), properties);
    }

    @Test
    @DisplayName("★ 总开关关 ⇒ DISABLED（不调模型、不写库）")
    void disabledByDefault() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        StubJudge judge = new StubJudge(List.of(add("不该被记下")));
        LongTermMemoryLearner learner = learner(repository, storeWith("u1", 5), judge, props(false, 3, 1500));

        LongTermMemoryOutcome outcome = learner.learn("u1");

        assertEquals(LongTermMemoryOutcome.Status.DISABLED, outcome.status());
        assertTrue(repository.contentsByUser().isEmpty());
    }

    @Test
    @DisplayName("★ 没到抽取门槛 ⇒ BELOW_THRESHOLD（不值得叫一次模型）")
    void belowThreshold() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        StubJudge judge = new StubJudge(List.of(add("不该被记下")));
        LongTermMemoryLearner learner = learner(repository, storeWith("u1", 2), judge, props(true, 3, 1500));
        learner.ensureCursor("u1");

        LongTermMemoryOutcome outcome = learner.learn("u1");

        assertEquals(LongTermMemoryOutcome.Status.BELOW_THRESHOLD, outcome.status());
        assertTrue(repository.contentsByUser().isEmpty());
    }

    @Test
    @DisplayName("★ 没有待学习的发言 ⇒ NOTHING_PENDING")
    void nothingPending() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        StubJudge judge = new StubJudge(List.of());
        LongTermMemoryLearner learner = learner(repository, new InMemoryChatMessageStore(), judge,
                props(true, 3, 1500));
        learner.ensureCursor("u1");

        assertEquals(LongTermMemoryOutcome.Status.NOTHING_PENDING, learner.learn("u1").status());
    }

    @Test
    @DisplayName("★ 游标缺失 ⇒ FAILED（不拿最新一条去补界线）")
    void missingCursorRefusesToLearn() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        StubJudge judge = new StubJudge(List.of(add("不该被记下")));
        LongTermMemoryLearner learner = learner(repository, storeWith("u1", 5), judge, props(true, 3, 1500));
        // ★ 故意不调 ensureCursor ⇒ 游标行不存在

        LongTermMemoryOutcome outcome = learner.learn("u1");

        assertEquals(LongTermMemoryOutcome.Status.FAILED, outcome.status());
        assertTrue(repository.contentsByUser().isEmpty());
    }

    @Test
    @DisplayName("★ 正常路径 ⇒ COMMITTED，记忆落库、游标推进")
    void learnsAndCommits() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        StubJudge judge = new StubJudge(List.of(add("只接受电子发票")));
        LongTermMemoryLearner learner = learner(repository, storeWith("u1", 5), judge, props(true, 3, 1500));
        learner.ensureCursor("u1");

        LongTermMemoryOutcome outcome = learner.learn("u1");

        assertEquals(LongTermMemoryOutcome.Status.COMMITTED, outcome.status());
        assertEquals(List.of("只接受电子发票"), repository.contentsByUser().get("u1"));
        assertFalse(outcome.changes().isEmpty());
    }

    @Test
    @DisplayName("★ 学完再学一次 ⇒ NOTHING_PENDING（增量，不是全量重学）")
    void learnsIncrementally() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        ChatMessageStore store = storeWith("u1", 5);
        StubJudge judge = new StubJudge(List.of(add("只接受电子发票")));
        LongTermMemoryLearner learner = learner(repository, store, judge, props(true, 3, 1500));
        learner.ensureCursor("u1");

        assertEquals(LongTermMemoryOutcome.Status.COMMITTED, learner.learn("u1").status());
        // ★ 游标已经推到最后一条 ⇒ 再学没有新素材
        assertEquals(LongTermMemoryOutcome.Status.NOTHING_PENDING, learner.learn("u1").status());
    }

    @Test
    @DisplayName("★ 游标被别人推进过 ⇒ 本批放弃（CAS 挡住重复学习）")
    void casRejectsStaleCursor() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        ChatMessageStore store = storeWith("u1", 5);
        StubJudge judge = new StubJudge(List.of(add("只接受电子发票")));
        LongTermMemoryLearner learner = learner(repository, store, judge, props(true, 3, 1500));
        learner.ensureCursor("u1");

        // ★ 模拟「读完之后、提交之前，别人抢先提交了」：
        //   游标被推进 ⇒ 本批的 CAS 必然失败 ⇒ 一条都不能写。
        judge.onJudge = () -> repository.commitBackground("u1", null, "99999",
                new LongTermMemoryEdit(List.of(), List.of(), List.of(), List.of(), false));

        LongTermMemoryOutcome outcome = learner.learn("u1");
        assertEquals(LongTermMemoryOutcome.Status.FAILED, outcome.status(),
                "游标被别人推进过 ⇒ 本批必须放弃");
        assertTrue(repository.contentsByUser().getOrDefault("u1", List.of()).isEmpty(),
                "CAS 失败时一条记忆都不该写进去");
    }

    @Test
    @DisplayName("★ 拿不到锁 ⇒ BUSY（同一个用户不并发学）")
    void busyWhenLocked() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        StubJudge judge = new StubJudge(List.of());
        LongTermMemoryLock lock = new LongTermMemoryLock();
        LongTermMemoryLearner learner = new LongTermMemoryLearner(repository, storeWith("u1", 5),
                judge, lock, props(true, 3, 1500));
        learner.ensureCursor("u1");
        assertTrue(lock.tryAcquire("u1"));

        assertEquals(LongTermMemoryOutcome.Status.BUSY, learner.learn("u1").status());
    }

    @Test
    @DisplayName("★ 裁决失败 ⇒ FAILED，一条都不写（fail-closed）")
    void judgeFailureWritesNothing() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        StubJudge judge = new StubJudge(List.of());
        judge.failure = new IllegalStateException("模型返回的不是 JSON");
        LongTermMemoryLearner learner = learner(repository, storeWith("u1", 5), judge, props(true, 3, 1500));
        learner.ensureCursor("u1");

        assertEquals(LongTermMemoryOutcome.Status.FAILED, learner.learn("u1").status());
        assertTrue(repository.contentsByUser().isEmpty());
    }

    @Test
    @DisplayName("★ 站56：裁决输出格式漂移 ⇒ 本批跳过（一条不写），但【游标推进】—— 不再永久卡死")
    void formatDriftSkipsBatchButAdvancesCursor() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        StubJudge judge = new StubJudge(List.of());
        judge.failure = new LongTermMemoryJudge.JudgeFormatException("模型答了但不是 JSON");
        LongTermMemoryLearner learner = learner(repository, storeWith("u1", 5), judge, props(true, 3, 1500));
        learner.ensureCursor("u1");
        String before = repository.loadCursor("u1").lastMessageId();

        LongTermMemoryOutcome outcome = learner.learn("u1");

        assertEquals(LongTermMemoryOutcome.Status.SKIPPED_FORMAT, outcome.status());
        assertTrue(repository.contentsByUser().getOrDefault("u1", List.of()).isEmpty(),
                "本批一条记忆都不该写（只推进游标，不写任何记忆行）");
        String after = repository.loadCursor("u1").lastMessageId();
        assertNotEquals(before, after,
                "游标必须推进 —— 否则同一批会被反复重判、反复失败，学习就此卡死（真机踩过：游标停了一天没动）");
        // ★ 关键后果：下一轮不再拿同一批去判 ⇒ 不会每轮多烧一次模型调用
        assertEquals(LongTermMemoryOutcome.Status.NOTHING_PENDING, learner.learn("u1").status(),
                "跳过之后不该再拿同一批反复重判");
    }

    @Test
    @DisplayName("★ 站56：模型压根没答（超时/连不上）⇒ FAILED 且【游标不推进】（这批要留着下一轮再学）")
    void modelUnavailableKeepsBatchForNextRound() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        StubJudge judge = new StubJudge(List.of());
        judge.failure = new LongTermMemoryJudge.ModelUnavailableException("模型调用失败",
                new IllegalStateException("connect timed out"));
        LongTermMemoryLearner learner = learner(repository, storeWith("u1", 5), judge, props(true, 3, 1500));
        learner.ensureCursor("u1");
        String before = repository.loadCursor("u1").lastMessageId();

        LongTermMemoryOutcome outcome = learner.learn("u1");

        assertEquals(LongTermMemoryOutcome.Status.FAILED, outcome.status());
        assertTrue(repository.contentsByUser().isEmpty());
        assertEquals(before, repository.loadCursor("u1").lastMessageId(),
                "模型没答 ⇒ 这批必须留着下一轮再学（跳过就等于永久丢失）");
    }

    @Test
    @DisplayName("★ 容量装不下 ⇒ CAPACITY_EXCEEDED，本批不写")
    void capacityExceeded() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        List<LongTermMemoryDecision> decisions = new ArrayList<>();
        decisions.add(add("一".repeat(200)));
        decisions.add(add("二".repeat(200)));
        StubJudge judge = new StubJudge(decisions);
        LongTermMemoryLearner learner = learner(repository, storeWith("u1", 5), judge, props(true, 3, 120));
        learner.ensureCursor("u1");

        assertEquals(LongTermMemoryOutcome.Status.CAPACITY_EXCEEDED, learner.learn("u1").status());
        assertTrue(repository.contentsByUser().isEmpty());
    }
}
