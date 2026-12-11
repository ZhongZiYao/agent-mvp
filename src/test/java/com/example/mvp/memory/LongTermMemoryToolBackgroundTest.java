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
 * ★ 站 32 阶段九.5：<b>两条写入路径怎么分工</b> —— 同一件事不写两遍，工具漏的能补上。
 *
 * <h3>★ 为什么要有这一层</h3>
 * <p>长期记忆有<b>两条写入路径</b>，都会拿到同一条用户发言：</p>
 * <ol>
 *   <li><b>工具写</b>（{@code remember_memory}）：模型在当轮对话里当场调 ⇒ 0 延迟，
 *       但<b>只知道这一条消息</b>，而且一次只能写一条 ⇒ 消息里说了两件事、它只写一件，
 *       另一件就没人管了；</li>
 *   <li><b>后台裁决写</b>：轮次结束后异步抽取 ⇒ 看到整批 + 背景 + 已有记忆，覆盖全。</li>
 * </ol>
 *
 * <p>★ 阶段九第一版让后台<b>整条跳过</b>工具处理过的消息（按 {@code source_message_id}）
 * ⇒ 「绝不重复写」是确定的，但「工具只记了一件」时<b>另一件永久丢失</b>。</p>
 *
 * <p>★ 阶段九.5 改成：<b>后台重新裁决这条消息</b>，靠「同一件事不写两遍」的判重来挡重复
 * ⇒ <b>宁可多记，也不能漏记</b>（口径与 ragent 一致：
 * 它的后台学习同样不跳过被工具处理过的发言，靠 Judge 对照已有记忆去重）。</p>
 *
 * <p>★ <b>裁决器按「它真的看到的那批发言」来判</b>（不是写死结论）：
 * 这样「跳没跳过」「判没判重」才能被真的钉住 ——
 * 一旦行为退化，断言立刻变红。</p>
 */
class LongTermMemoryToolBackgroundTest {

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

    /** 带来源消息号的决策（对齐 ragent：模型自己指认事实出自哪条发言）。 */
    private static LongTermMemoryDecision addFrom(String content, String sourceMessageId) {
        return new LongTermMemoryDecision(LongTermMemoryDecision.Action.ADD, null, content,
                sourceMessageId, LocalDateTime.now());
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

    /** 让工具为第 0 条发言写一条记忆（模拟「模型当场记了一件事」）。 */
    private static void toolWrites(InMemoryLongTermMemoryRepository repository, ChatMessage message,
                                   String content) {
        RememberMemoryTool tool = new RememberMemoryTool(repository, props(true));
        RuntimeContext ctx = RuntimeContext.builder().userId("u1").sessionId("s1")
                .put(LongTermMemoryContextKeys.REPLY_TO_MESSAGE_ID, message.messageId())
                .build();
        String result = tool.rememberMemory(content, ctx);
        assertTrue(result.contains("已保存成功"), "工具应当写入成功，实际: " + result);
    }

    @Test
    @DisplayName("★ 工具漏掉的那件事会被后台补上（宁可多记，不能漏记）")
    void backgroundFillsWhatTheToolMissed() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        ChatMessageStore store = new InMemoryChatMessageStore();
        List<ChatMessage> messages = speak(store, "u1",
                "记住，我不接受电话催收，只接受短信通知", "第二条", "第三条");

        // ── 工具当场只记了其中一件（「只接受短信通知」被漏掉）──
        toolWrites(repository, messages.get(0), "不接受电话催收");
        assertEquals(List.of("不接受电话催收"), repository.contentsByUser().get("u1"));

        // ── 后台裁决这条消息时，模型判出两件 ──
        //   ★ 裁决器【必须从它真的看到的那批发言里】读事实：
        //   如果这条消息被「整条跳过」，裁决器就看不到它 ⇒ 也判不出那两件 ⇒ 用例变红。
        StubJudge judge = new StubJudge(batch -> {
            for (ChatMessage msg : batch) {
                if (msg.content().contains("催收")) {
                    return List.of(add("不接受电话催收"), add("只接受短信通知"));
                }
            }
            return List.of();
        });
        LongTermMemoryLearner learner = learner(repository, store, judge, props(true, 3, 1500));
        learner.ensureCursor("u1");

        learner.learn("u1");

        List<String> contents = repository.contentsByUser().get("u1");
        assertTrue(contents.contains("只接受短信通知"),
                "★ 工具漏掉的那一件必须被后台补上（否则就是漏记），实际: " + contents);
        assertEquals(2, contents.size(),
                "同一件事不该写两遍，不同的两件都要在，实际: " + contents);
    }

    @Test
    @DisplayName("★ 同一件事不会写两遍（工具记过的，裁决再判一次也写不进去）")
    void sameFactIsNotWrittenTwice() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        ChatMessageStore store = new InMemoryChatMessageStore();
        List<ChatMessage> messages = speak(store, "u1",
                "记住，我不接受电话催收", "第二条", "第三条");

        toolWrites(repository, messages.get(0), "不接受电话催收");

        // 裁决器把同一件事换个说法再判一次（归一化后相等 ⇒ 判重应当挡住）
        //   ★ 同样要【从它看到的那批发言里】读事实，否则这条用例证明不了什么。
        StubJudge judge = new StubJudge(batch -> {
            for (ChatMessage msg : batch) {
                if (msg.content().contains("催收")) {
                    return List.of(add("我不接受电话催收"));
                }
            }
            return List.of();
        });
        LongTermMemoryLearner learner = learner(repository, store, judge, props(true, 3, 1500));
        learner.ensureCursor("u1");

        learner.learn("u1");

        assertEquals(List.of("不接受电话催收"), repository.contentsByUser().get("u1"),
                "同一件事不该写两遍，实际: " + repository.contentsByUser().get("u1"));
    }

    @Test
    @DisplayName("★ 工具处理过的消息仍进裁决器（这是补上漏记的前提）")
    void handledMessageIsStillJudged() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        ChatMessageStore store = new InMemoryChatMessageStore();
        List<ChatMessage> messages = speak(store, "u1",
                "记住，我不接受电话催收", "第二条", "第三条");

        toolWrites(repository, messages.get(0), "不接受电话催收");

        StubJudge judge = new StubJudge(batch -> List.of());
        LongTermMemoryLearner learner = learner(repository, store, judge, props(true, 3, 1500));
        learner.ensureCursor("u1");

        learner.learn("u1");

        assertNotNull(judge.seen, "裁决器应该被调用过");
        assertTrue(judge.seen.contains(messages.get(0)),
                "★ 工具处理过的那条消息【必须】仍进裁决器，否则工具漏掉的事实没人补");
        assertEquals(3, judge.seen.size(), "本批一条都不该被裁掉，实际: " + judge.seen.size());
    }

    @Test
    @DisplayName("★ 一条发言说了好几件事 ⇒ 分别记成好几条")
    void multipleFactsInOneBatchBecomeMultipleMemories() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        ChatMessageStore store = new InMemoryChatMessageStore();
        speak(store, "u1", "第一条", "第二条", "第三条");

        StubJudge judge = new StubJudge(batch ->
                List.of(add("只接受电子发票"), add("收货地址在杭州市西湖区文三路")));
        LongTermMemoryLearner learner = learner(repository, store, judge, props(true, 3, 1500));
        learner.ensureCursor("u1");

        learner.learn("u1");

        assertEquals(List.of("只接受电子发票", "收货地址在杭州市西湖区文三路"),
                repository.contentsByUser().get("u1"),
                "一条发言里的两件事应当分别记下来");
    }

    @Test
    @DisplayName("★ 后台写进去的记忆，来源指向【真正出自的那句话】")
    void backgroundMemoryCarriesTheRightSource() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        ChatMessageStore store = new InMemoryChatMessageStore();
        List<ChatMessage> messages = speak(store, "u1", "第一条", "第二条里有件事", "第三条");

        // 裁决器从它看到的那批发言里读事实，并指认「这条事实出自哪一句」
        StubJudge judge = new StubJudge(batch -> {
            for (ChatMessage msg : batch) {
                if (msg.content().contains("第二条")) {
                    return List.of(addFrom("第二条里那件事", msg.messageId()));
                }
            }
            return List.of();
        });
        LongTermMemoryLearner learner = learner(repository, store, judge, props(true, 3, 1500));
        learner.ensureCursor("u1");

        learner.learn("u1");

        List<LongTermMemoryItem> items = repository.listActiveItems("u1");
        assertEquals(1, items.size(), "应当只写进一条，实际: " + items.size());
        assertEquals(messages.get(1).messageId(), items.get(0).sourceMessageId(),
                "★ 来源必须指向【真正出自的那句话】，不是「本批最后一条」");
    }

    @Test
    @DisplayName("★ 老数据（没有来源消息号）不影响裁决（不算「已处理」）")
    void legacyItemsWithoutSourceDoNotBlockJudging() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        ChatMessageStore store = new InMemoryChatMessageStore();
        speak(store, "u1", "第一条", "第二条", "第三条");
        repository.put("u1", "只接受电子发票");

        StubJudge judge = new StubJudge(batch -> List.of());
        LongTermMemoryLearner learner = learner(repository, store, judge, props(true, 3, 1500));
        learner.ensureCursor("u1");

        learner.learn("u1");

        assertNotNull(judge.seen);
        assertEquals(3, judge.seen.size(), "本批一条都不该被裁掉，实际: " + judge.seen.size());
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
                "工具必须把本轮消息号记进来源，否则无法追溯这条记忆是从哪句话来的");
        assertEquals(LongTermMemoryItem.SOURCE_FLUSH,
                repository.listActiveItems("u1").get(0).sourceType(),
                "工具写的记忆要标 FLUSH（模型主动落盘），与后台抽的 BACKGROUND 区分开");
    }

    @Test
    @DisplayName("★ 没有本轮消息号时也能写（只是没法追溯）")
    void toolWithoutMessageIdStillWrites() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        RememberMemoryTool tool = new RememberMemoryTool(repository, props(true));
        RuntimeContext ctx = RuntimeContext.builder().userId("u1").sessionId("s1").build();

        String result = tool.rememberMemory("只接受电子发票", ctx);

        assertTrue(result.contains("已保存成功"), "实际: " + result);
        assertNull(repository.listActiveItems("u1").get(0).sourceMessageId());
    }

    @Test
    @DisplayName("★ 后台学习在【轮次结束】才触发（工具写入已落库 ⇒ 后台看得见）")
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
