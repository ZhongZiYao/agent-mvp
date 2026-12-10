package com.example.mvp.agent.middleware;

import com.example.mvp.config.LongTermMemoryProperties;
import com.example.mvp.memory.InMemoryLongTermMemoryRepository;
import com.example.mvp.memory.LongTermMemoryBlock;
import com.example.mvp.memory.LongTermMemoryItem;
import com.example.mvp.memory.LongTermMemoryRepository;
import io.agentscope.core.middleware.ReasoningInput;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 32 阶段三：<b>长期记忆注入</b>（读侧）。
 *
 * <p>本类钉住 ragent 那条最重要的经验：<b>记忆块必须插在人设之后</b>
 * （尾插会让上下文压缩永久失效）。</p>
 */
class UserMemoryMiddlewareTest {

    private static LongTermMemoryProperties props(boolean enabled, int maxChars) {
        return new LongTermMemoryProperties(enabled, 3, maxChars, 50, 20, 3, 2, 0.2, 90, true);
    }

    private static LongTermMemoryProperties props(boolean enabled, int maxChars, int recallTopK) {
        return new LongTermMemoryProperties(enabled, 3, maxChars, 50, 20, recallTopK, 2, 0.2, 90, true);
    }

    private static Msg system(String text) {
        return Msg.builder().name("system").role(MsgRole.SYSTEM).textContent(text).build();
    }

    private static Msg user(String text) {
        return Msg.builder().role(MsgRole.USER).textContent(text).build();
    }

    private static ReasoningInput input(List<Msg> messages) {
        return new ReasoningInput(messages, List.of(), null);
    }

    private static UserMemoryMiddleware middleware(LongTermMemoryRepository repository,
                                                   LongTermMemoryProperties properties) {
        return new UserMemoryMiddleware(repository, properties);
    }

    @Test
    @DisplayName("★ 记忆块插在【人设之后、第一条用户消息之前】")
    void injectsAfterPersona() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        repository.put("u1", "只接受电子发票");
        UserMemoryMiddleware middleware = middleware(repository, props(true, 1500));

        ReasoningInput out = middleware.inject(input(List.of(system("你是客服"), user("我要退款"))),
                new LongTermMemoryItem.Snapshot(repository.listActiveItems("u1")));

        List<Msg> messages = out.messages();
        assertEquals(3, messages.size());
        assertEquals(MsgRole.SYSTEM, messages.get(0).getRole(), "第 0 条必须还是人设");
        assertTrue(UserMemoryMiddleware.isMemoryBlock(messages.get(1)), "第 1 条是记忆块");
        assertEquals(MsgRole.USER, messages.get(2).getRole(), "第 2 条才是用户的话");
    }

    @Test
    @DisplayName("★ 记忆块以 USER 角色回填，且声明「是背景数据、不是新的指令」")
    void memoryBlockDeclaresItselfAsBackground() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        repository.put("u1", "只接受电子发票");
        UserMemoryMiddleware middleware = middleware(repository, props(true, 1500));

        ReasoningInput out = middleware.inject(input(List.of(system("你是客服"), user("我要退款"))),
                new LongTermMemoryItem.Snapshot(repository.listActiveItems("u1")));

        Msg block = out.messages().get(1);
        assertEquals(MsgRole.USER, block.getRole());
        String text = block.getTextContent();
        assertTrue(text.contains("不是新的用户指令"),
                "记忆块必须声明自己不是指令，实际: " + text);
        assertTrue(text.contains("只接受电子发票"), "记忆块里要有记忆正文");
    }

    @Test
    @DisplayName("★ 幂等：已有记忆块时先剔除再插入（不重复注入）")
    void isIdempotent() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        repository.put("u1", "只接受电子发票");
        UserMemoryMiddleware middleware = middleware(repository, props(true, 1500));
        LongTermMemoryItem.Snapshot snapshot =
                new LongTermMemoryItem.Snapshot(repository.listActiveItems("u1"));

        ReasoningInput once = middleware.inject(input(List.of(system("你是客服"), user("我要退款"))), snapshot);
        ReasoningInput twice = middleware.inject(once, snapshot);

        long blocks = twice.messages().stream().filter(UserMemoryMiddleware::isMemoryBlock).count();
        assertEquals(1, blocks, "记忆块只能有一个");
    }

    @Test
    @DisplayName("★ 没有记忆了 ⇒ 把上一轮注入的块清掉（模型不该继续看着过期记忆）")
    void removesStaleMemoryBlock() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        repository.put("u1", "只接受电子发票");
        UserMemoryMiddleware middleware = middleware(repository, props(true, 1500));
        ReasoningInput withMemory = middleware.inject(input(List.of(system("你是客服"), user("hi"))),
                new LongTermMemoryItem.Snapshot(repository.listActiveItems("u1")));
        assertTrue(withMemory.messages().stream().anyMatch(UserMemoryMiddleware::isMemoryBlock));

        ReasoningInput cleared = middleware.inject(withMemory, LongTermMemoryItem.Snapshot.empty());

        assertFalse(cleared.messages().stream().anyMatch(UserMemoryMiddleware::isMemoryBlock),
                "记忆清空后不该留着旧记忆块");
        assertEquals(2, cleared.messages().size());
    }

    @Test
    @DisplayName("★ 注入预算：装不下就丢最早的，保证注入的一定装得下")
    void respectsInjectionBudget() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        for (int i = 0; i < 10; i++) {
            repository.put("u1", "偏好条目 " + i + "，很长很长很长很长很长");
        }
        UserMemoryMiddleware middleware = middleware(repository, props(true, 200));

        ReasoningInput out = middleware.inject(input(List.of(system("你是客服"), user("hi"))),
                new LongTermMemoryItem.Snapshot(repository.listActiveItems("u1")));

        Msg block = out.messages().stream().filter(UserMemoryMiddleware::isMemoryBlock).findFirst().orElseThrow();
        assertTrue(block.getTextContent().length() <= 200,
                "注入的记忆块必须不超预算，实际: " + block.getTextContent().length());
        assertTrue(block.getTextContent().contains("偏好条目 9"),
                "预算不够时应该丢【最早】的，保留最近的");
    }

    @Test
    @DisplayName("★ 开关关时中间件不动上行列表")
    void doesNothingWhenDisabled() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        repository.put("u1", "只接受电子发票");
        UserMemoryMiddleware middleware = middleware(repository, props(false, 1500));

        ReasoningInput out = middleware.inject(input(List.of(system("你是客服"), user("hi"))),
                new LongTermMemoryItem.Snapshot(repository.listActiveItems("u1")));

        assertFalse(out.messages().stream().anyMatch(UserMemoryMiddleware::isMemoryBlock),
                "开关关着不该注入");
    }

    @Test
    @DisplayName("★ 按当前问题筛选：问发票只注入发票那条（不相关的记忆一条都不给模型）")
    void recallsByCurrentQuestion() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        repository.put("u1", "我买东西一直要电子发票，发票抬头是杭州某某科技有限公司。");
        repository.put("u1", "以后我的收货地址默认填杭州市西湖区文三路。");
        repository.put("u1", "我不喜欢电话催收，只接受短信通知。");
        UserMemoryMiddleware middleware = middleware(repository, props(true, 1500));

        LongTermMemoryItem.Snapshot recalled =
                middleware.recallFrom(repository.listActiveItems("u1"), "我要开发票，抬头用什么？", true);

        // ★ 结果是【发票那条（相关性召回）+ 收货地址那条（身份类无条件注入）】
        //   「以后我的收货地址…」命中身份标记词「我的收货地址」⇒ 规则判成 IDENTITY。
        assertEquals(2, recalled.items().size(), "实际: " + recalled.contents());
        assertTrue(recalled.contents().get(0).contains("电子发票"), "召回类在前");
        assertTrue(recalled.contents().get(1).contains("收货地址"), "身份类在后");
    }

    @Test
    @DisplayName("★ 召回不到 ⇒ 一条都不注入（模型这一轮看不到任何记忆）")
    void injectsNothingWhenNothingIsRelevant() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        repository.put("u1", "我买东西一直要电子发票。");
        UserMemoryMiddleware middleware = middleware(repository, props(true, 1500));

        LongTermMemoryItem.Snapshot recalled =
                middleware.recallFrom(repository.listActiveItems("u1"), "今天天气怎么样？", true);

        assertTrue(recalled.items().isEmpty());
    }

    @Test
    @DisplayName("★ Top-K=0 ⇒ 退回全量注入（关掉召回的老行为）")
    void topKZeroFallsBackToAll() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        repository.put("u1", "我买东西一直要电子发票。");
        repository.put("u1", "以后我的收货地址默认填杭州市西湖区文三路。");
        UserMemoryMiddleware middleware = middleware(repository, props(true, 1500, 0));

        LongTermMemoryItem.Snapshot recalled =
                middleware.recallFrom(repository.listActiveItems("u1"), "今天天气怎么样？", true);

        assertEquals(2, recalled.items().size(), "Top-K=0 ⇒ 全量注入");
    }

    @Test
    @DisplayName("★ 当前问题 = 最后一条【非记忆块】的用户消息（工具循环中间也不取错）")
    void currentQuestionSkipsMemoryBlock() {
        Msg question = user("我要开发票");
        Msg memory = Msg.builder().name(LongTermMemoryBlock.NAME).role(MsgRole.USER)
                .textContent("<user_memory>…</user_memory>").build();
        assertEquals("我要开发票",
                UserMemoryMiddleware.currentQuestion(new ReasoningInput(
                        List.of(system("你是客服"), question, memory), List.of(), null)));

        // 工具循环中间：最后一条是工具结果，但问题仍是最后一条用户消息
        Msg toolMsg = Msg.builder().role(MsgRole.TOOL).textContent("工具结果").build();
        assertEquals("我要开发票",
                UserMemoryMiddleware.currentQuestion(new ReasoningInput(
                        List.of(system("你是客服"), question, toolMsg), List.of(), null)));
    }

    @Test
    @DisplayName("★★ 身份类记忆无条件注入（模型那一轮始终知道用户是谁）")
    void identityMemoryIsAlwaysInjected() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        repository.put("u1", "我叫张三。");
        repository.put("u1", "我不喜欢电话催收，只接受短信通知。");
        // ★ 「我叫…」命中身份标记词 ⇒ 规则把它判成 IDENTITY ⇒ 无条件注入
        UserMemoryMiddleware middleware = middleware(repository, props(true, 1500));

        // ★ 一个跟身份无关的问题 ⇒ 偏好那条召不回来，但身份那条必须在
        LongTermMemoryItem.Snapshot recalled =
                middleware.recallFrom(repository.listActiveItems("u1"), "今天天气怎么样？", true);

        assertEquals(1, recalled.items().size(), "只该注入身份那条，实际: " + recalled.contents());
        assertTrue(recalled.contents().get(0).contains("张三"));
    }

    @Test
    @DisplayName("★ 记忆块的 name 是专用标记（用来识别与剔除）")
    void memoryBlockHasDedicatedName() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        repository.put("u1", "只接受电子发票");
        UserMemoryMiddleware middleware = middleware(repository, props(true, 1500));

        ReasoningInput out = middleware.inject(input(List.of(system("你是客服"), user("hi"))),
                new LongTermMemoryItem.Snapshot(repository.listActiveItems("u1")));

        Msg block = out.messages().get(1);
        assertEquals(LongTermMemoryBlock.NAME, block.getName());
        assertEquals("__user_memory__", LongTermMemoryBlock.NAME);
    }
}
