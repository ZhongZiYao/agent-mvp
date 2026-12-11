package com.example.mvp.memory;

import com.example.mvp.agent.tool.RememberMemoryTool;
import com.example.mvp.concurrency.SessionLock;
import com.example.mvp.concurrency.UserConcurrencyGate;
import com.example.mvp.config.ChatConfig;
import com.example.mvp.config.LongTermMemoryProperties;
import com.example.mvp.service.chatlog.ChatMessage;
import com.example.mvp.service.chatlog.ChatMessageStore;
import com.example.mvp.service.chatlog.ChatSessionService;
import com.example.mvp.service.chatlog.InMemoryChatMessageStore;
import com.example.mvp.service.chatlog.InMemoryChatSessionStore;
import io.agentscope.core.agent.RuntimeContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 32 阶段九：<b>按消息号去重</b> —— 工具处理过的消息，后台裁决不再抽一遍。
 *
 * <h3>★ 这是在钉什么</h3>
 * <p>长期记忆有<b>两条写入路径</b>：模型当场调 {@code remember_memory}（0 延迟），
 * 以及对话结束后异步裁决（覆盖全，晚 10~40 秒）。
 * 两条路都会处理<b>同一条用户消息</b> ⇒ 同一条事实被写两遍
 * （实测：「不接受电话催收」+「我不接受电话催收」）。</p>
 *
 * <p>解法对齐 ragent 的 {@code REPLY_TO_MESSAGE_ID} 机制：
 * 工具把<b>本轮消息的业务消息号</b>记进 {@code source_message_id}，
 * 后台裁决据此<b>跳过</b>这些消息 ⇒ 同一条消息只被处理一次
 * ⇒ 这是<b>确定性</b>的（不依赖模型自觉，也不依赖内容归一化能不能对上）。</p>
 *
 * <p>⚠️ 本类同时钉住 <b>id 口径</b>：{@code source_message_id} 里
 * 后台裁决写的是业务消息号 ⇒ 工具也必须写业务消息号，
 * 否则这条机制永远匹配不上（口径错了，功能看着还在、其实没生效）。</p>
 *
 * <p>★ <b>裁决器按「它真的看到的那批发言」来判</b>（不是写死结论）：
 * 这样「跳过有没有生效」才能被真的钉住 ——
 * 一旦跳过失效，裁决器就会看到那条消息、就会写出第二条记忆，断言立刻变红。</p>
 */
class LongTermMemoryDedupByMessageTest {

    /** 可编排的裁决器：按它实际看到的那批发言出结论，并把「它看到了什么」记下来。 */
    private static final class StubJudge extends LongTermMemoryJudge {
        private final Function<List<ChatMessage>, List<LongTermMemoryDecision>> plan;
        /** 裁决器实际看到的那一批发言（null = 根本没被调用）。 */
        private List<ChatMessage> seen;

        StubJudge(Function<List<ChatMessage>, List<LongTermMemoryDecision>> plan) {
            super(null, null);
            this.plan = plan;
        }

        @Override
        public LongTermMemoryDecision.Judgement judge(List<LongTermMemoryItem> existing,
                                                       List<ChatMessage> batch,
                                                       List<ChatMessage> background,
                                                       int maxChars) {
            this.seen = new ArrayList<>(batch);
            return new LongTermMemoryDecision.Judgement(plan.apply(this.seen), "测试裁决");
        }
    }

    private static LongTermMemoryDecision add(String content) {
        return new LongTermMemoryDecision(LongTermMemoryDecision.Action.ADD, null, content,
                null, LocalDateTime.now());
    }

    private static LongTermMemoryProperties props(boolean enabled, int minTurns, int maxChars) {
        return new LongTermMemoryProperties(enabled, minTurns, maxChars, 50, 20, 90, true);
    }

    /** 工具侧只需要开关，其余用默认值。 */
    private static LongTermMemoryProperties props(boolean enabled) {
        return props(enabled, 3, 1500);
    }

    private static LongTermMemoryLearner learner(LongTermMemoryRepository repository,
                                                  ChatMessageStore messageStore,
                                                  LongTermMemoryJudge judge,
                                                  LongTermMemoryProperties properties) {
        return new LongTermMemoryLearner(repository, messageStore, judge,
                new LongTermMemoryLock(), properties);
    }

    /** 造 N 条用户发言，返回它们（业务消息号用来对齐 source_message_id）。 */
    private static List<ChatMessage> speak(ChatMessageStore store, String userId, String... contents) {
        List<ChatMessage> out = new ArrayList<>();
        for (String content : contents) {
            out.add(store.append(ChatMessage.user("s1", userId, content)));
        }
        return out;
    }

    /** 裁决器：照抄它看到的第一条发言 ⇒ 跳过失效时它就会把那条消息再记一遍。 */
    private static final Function<List<ChatMessage>, List<LongTermMemoryDecision>> ECHO_FIRST =
            batch -> batch.isEmpty() ? List.of() : List.of(add(batch.get(0).content()));

    @Test
    @DisplayName("★ 工具处理过的消息不再交给裁决器（确定性去重，不靠模型自觉）")
    void skipsMessagesAlreadyHandledByTool() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        ChatMessageStore store = new InMemoryChatMessageStore();
        List<ChatMessage> messages = speak(store, "u1",
                "记住，我不接受电话催收", "第二条", "第三条");
        // ★ 工具已经为第 1 条写过一条记忆（source_message_id = 该消息的业务消息号）
        repository.putWithSource("u1", "不接受电话催收", messages.get(0).messageId());

        StubJudge judge = new StubJudge(ECHO_FIRST);
        LongTermMemoryLearner learner = learner(repository, store, judge, props(true, 3, 1500));
        learner.ensureCursor("u1");

        learner.learn("u1");

        assertNotNull(judge.seen, "裁决器应该被调用过");
        assertEquals(2, judge.seen.size(), "工具处理过的那条不该再进裁决，实际: " + judge.seen.size());
        assertFalse(judge.seen.contains(messages.get(0)), "裁决器不该再看到那条消息");
        // ★ 工具那条 + 裁决器从「第二条」抽出来的一条 = 2 条
        //   （一旦跳过失效，裁决器会看到第 1 条 ⇒ 变成 3 条 ⇒ 这里变红）
        assertEquals(2, repository.contentsByUser().get("u1").size(),
                "同一条消息不该被处理两次，实际: " + repository.contentsByUser().get("u1"));
        // ★ 游标要推过【原始批次】的最后一条（含被跳过的那条）
        //   ⇒ 否则被跳过的消息会被反复重读、反复重跳。
        assertEquals(String.valueOf(messages.get(2).id()),
                repository.loadCursor("u1").lastMessageId(),
                "游标应推进到原始批次的最后一条");
    }

    @Test
    @DisplayName("★ 没有被工具处理过的消息 ⇒ 一条都不裁剪（裁决器看到全批）")
    void keepsWholeBatchWhenNothingHandled() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        ChatMessageStore store = new InMemoryChatMessageStore();
        speak(store, "u1", "第一条", "第二条", "第三条");
        // ★ 有一条记忆，但它没有来源消息号（老数据 / 人工塞的）⇒ 不该被当成「处理过」
        repository.put("u1", "只接受电子发票");

        StubJudge judge = new StubJudge(ECHO_FIRST);
        LongTermMemoryLearner learner = learner(repository, store, judge, props(true, 3, 1500));
        learner.ensureCursor("u1");

        learner.learn("u1");

        assertNotNull(judge.seen);
        assertEquals(3, judge.seen.size(), "不该裁剪任何消息，实际: " + judge.seen.size());
    }

    @Test
    @DisplayName("★ 本批全被工具处理过 ⇒ 不调裁决、只推进游标（否则永远卡在这一批）")
    void advancesCursorWhenWholeBatchHandled() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        ChatMessageStore store = new InMemoryChatMessageStore();
        List<ChatMessage> messages = speak(store, "u1", "第一条", "第二条", "第三条");
        for (ChatMessage msg : messages) {
            repository.putWithSource("u1", "已经记过：" + msg.content(), msg.messageId());
        }

        StubJudge judge = new StubJudge(ECHO_FIRST);
        LongTermMemoryLearner learner = learner(repository, store, judge, props(true, 3, 1500));
        learner.ensureCursor("u1");

        LongTermMemoryOutcome outcome = learner.learn("u1");

        assertNull(judge.seen, "本批没有要裁决的东西 ⇒ 不该调裁决器");
        assertEquals(LongTermMemoryOutcome.Status.NOTHING_PENDING, outcome.status());
        assertEquals(3, repository.contentsByUser().get("u1").size(), "不该新增记忆");
        // ★ 游标必须推进 ⇒ 否则下一轮又把这一批读一遍，永远卡住
        assertEquals(String.valueOf(messages.get(2).id()),
                repository.loadCursor("u1").lastMessageId(),
                "游标应推进到本批最后一条");
    }

    @Test
    @DisplayName("★ 工具写入时把本轮消息号记进 source_message_id")
    void toolRecordsSourceMessageId() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        RememberMemoryTool tool = new RememberMemoryTool(repository, props(true));
        RuntimeContext ctx = RuntimeContext.builder().userId("u1").sessionId("s1")
                .put(LongTermMemoryContextKeys.REPLY_TO_MESSAGE_ID, "m1730000000abcd1234")
                .build();

        String result = tool.rememberMemory("只接受电子发票", ctx);

        assertTrue(result.contains("已保存成功"), "实际: " + result);
        assertEquals("m1730000000abcd1234",
                repository.listActiveItems("u1").get(0).sourceMessageId(),
                "工具必须把本轮消息号记进来源，否则后台裁决无从跳过");
        assertEquals(LongTermMemoryItem.SOURCE_FLUSH,
                repository.listActiveItems("u1").get(0).sourceType(),
                "工具写的记忆要标 FLUSH（模型主动落盘），与后台抽的 BACKGROUND 区分开");
    }

    @Test
    @DisplayName("★ 没有本轮消息号时也能写（只是没法被后台跳过）")
    void toolWithoutMessageIdStillWrites() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        RememberMemoryTool tool = new RememberMemoryTool(repository, props(true));
        RuntimeContext ctx = RuntimeContext.builder().userId("u1").sessionId("s1").build();

        String result = tool.rememberMemory("只接受电子发票", ctx);

        assertTrue(result.contains("已保存成功"), "实际: " + result);
        assertNull(repository.listActiveItems("u1").get(0).sourceMessageId());
    }

    @Test
    @DisplayName("★ 工具写 + 后台裁决 ⇒ 同一件事只入库一次（换个说法也不行）")
    void toolAndBackgroundDoNotDuplicate() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        ChatMessageStore store = new InMemoryChatMessageStore();
        List<ChatMessage> messages = speak(store, "u1",
                "记住，我仅接受电子发票", "第二条", "第三条");

        // ── 路径一：模型当场调工具（0 延迟）──
        RememberMemoryTool tool = new RememberMemoryTool(repository, props(true));
        RuntimeContext ctx = RuntimeContext.builder().userId("u1").sessionId("s1")
                .put(LongTermMemoryContextKeys.REPLY_TO_MESSAGE_ID, messages.get(0).messageId())
                .build();
        tool.rememberMemory("仅接受电子发票", ctx);
        assertEquals(1, repository.contentsByUser().get("u1").size());

        // ── 路径二：后台裁决 ──
        //   裁决器看到「电子发票」那句就会记一条【换个说法】的「只接受电子发票」——
        //   归一化后两者【不相等】⇒ 阶段八的内容判重挡不住 ⇒ 只有「跳过那条消息」能挡。
        StubJudge judge = new StubJudge(batch -> {
            for (ChatMessage msg : batch) {
                if (msg.content().contains("电子发票")) {
                    return List.of(add("只接受电子发票"));
                }
            }
            return List.of();
        });
        LongTermMemoryLearner learner = learner(repository, store, judge, props(true, 3, 1500));
        learner.ensureCursor("u1");

        learner.learn("u1");

        assertFalse(judge.seen.contains(messages.get(0)),
                "裁决器压根没看到那条消息 ⇒ 不可能再抽一遍");
        assertEquals(List.of("仅接受电子发票"), repository.contentsByUser().get("u1"),
                "同一件事只该入库一次，实际: " + repository.contentsByUser().get("u1"));
    }

    @Test
    @DisplayName("★ 后台学习在【轮次结束】才触发（工具写入已落库 ⇒ 后台不会重复抽这一条）")
    void learnTriggersAfterTheTurnNotOnUserMessage() throws Exception {
        ChatSessionService svc = new ChatSessionService(new InMemoryChatMessageStore(),
                new InMemoryChatSessionStore(), new SessionLock(1), new UserConcurrencyGate(5),
                new ChatConfig.ChatProperties("memory", 5, 1, 20, "truncate", 30));
        CountingLearner learner = new CountingLearner();
        svc.setMemoryLearner(learner);

        svc.recordUser("s1", "u1", "记住，我不接受电话催收");
        Thread.sleep(300);
        assertEquals(0, learner.learns,
                "用户消息落库时【不该】触发学习 —— 本轮工具还没跑，工具写的记忆还不存在");
        assertEquals(1, learner.ensures, "游标仍然要在入口建（消息落库之前）");

        svc.recordAssistant("s1", "u1", "好的，我已经记住了", "COMPLETED");
        assertTrue(learner.latch.await(5, java.util.concurrent.TimeUnit.SECONDS),
                "轮次结束后应当触发一次学习");
        assertEquals(1, learner.learns);
    }

    /** 只数次数的学习器（不碰任何真实依赖）。 */
    private static final class CountingLearner extends LongTermMemoryLearner {
        private final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        private volatile int learns;
        private volatile int ensures;

        CountingLearner() {
            super(null, null, null, null, null);
        }

        @Override
        public void ensureCursor(String userId) {
            ensures++;
        }

        @Override
        public LongTermMemoryOutcome learn(String userId) {
            learns++;
            latch.countDown();
            return LongTermMemoryOutcome.of(LongTermMemoryOutcome.Status.NOTHING_PENDING);
        }
    }
}
