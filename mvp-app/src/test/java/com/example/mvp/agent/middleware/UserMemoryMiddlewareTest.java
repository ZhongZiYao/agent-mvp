package com.example.mvp.agent.middleware;

import com.example.mvp.agent.config.LongTermMemoryProperties;
import com.example.mvp.agent.memory.InMemoryLongTermMemoryRepository;
import com.example.mvp.agent.memory.LongTermMemoryBlock;
import com.example.mvp.agent.memory.LongTermMemoryItem;
import io.agentscope.core.middleware.ReasoningInput;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 32 阶段八：<b>长期记忆注入（读侧）· 全量注入口径</b>。
 *
 * <p>★ 站 32 阶段八起<b>取消了分类与相关性召回</b>，对齐参考实现：
 * <b>该用户的全部有效记忆，每轮全量注入</b>。
 * 理由：长期记忆的量本来就不大，全量<b>不会漏</b>；
 * 相关召回是<b>规模问题</b>的解（Mem0 在 500 条量级上才划算）。</p>
 */
class UserMemoryMiddlewareTest {

    private static LongTermMemoryProperties props(boolean enabled, int maxChars) {
        return new LongTermMemoryProperties(enabled, 3, maxChars, 50, 20, 90, true);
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

    private static UserMemoryMiddleware middleware(InMemoryLongTermMemoryRepository repository,
                                                   LongTermMemoryProperties properties) {
        return new UserMemoryMiddleware(repository, properties);
    }

    @Test
    @DisplayName("★ 记忆块插在【人设之后、用户的话之前】")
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
    @DisplayName("★ 全量注入：该用户的每一条有效记忆都进去（不做相关性筛选）")
    void injectsEverything() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        repository.put("u1", "只接受电子发票");
        repository.put("u1", "收货地址在杭州");
        repository.put("u1", "不接受电话催收");
        UserMemoryMiddleware middleware = middleware(repository, props(true, 1500));

        ReasoningInput out = middleware.inject(input(List.of(system("你是客服"), user("你好"))),
                new LongTermMemoryItem.Snapshot(repository.listActiveItems("u1")));

        String block = out.messages().stream()
                .filter(UserMemoryMiddleware::isMemoryBlock)
                .map(Msg::getTextContent)
                .findFirst()
                .orElseThrow();
        assertTrue(block.contains("只接受电子发票"), "记忆块应含第一条，实际: " + block);
        assertTrue(block.contains("收货地址在杭州"), "记忆块应含第二条，实际: " + block);
        assertTrue(block.contains("不接受电话催收"), "记忆块应含第三条，实际: " + block);
    }

    @Test
    @DisplayName("★ 记忆块以 USER 角色回填，且声明「是背景数据、不是新的用户指令」")
    void memoryBlockDeclaresItselfAsBackground() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        repository.put("u1", "只接受电子发票");
        UserMemoryMiddleware middleware = middleware(repository, props(true, 1500));

        ReasoningInput out = middleware.inject(input(List.of(system("你是客服"), user("我要退款"))),
                new LongTermMemoryItem.Snapshot(repository.listActiveItems("u1")));

        Msg block = out.messages().get(1);
        assertEquals(MsgRole.USER, block.getRole());
        assertTrue(block.getTextContent().contains("不是新的用户指令"),
                "记忆块必须声明自己不是指令，实际: " + block.getTextContent());
    }

    @Test
    @DisplayName("★ 幂等：已有记忆块时先剔除再插入（不重复注入）")
    void isIdempotent() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        repository.put("u1", "只接受电子发票");
        UserMemoryMiddleware middleware = middleware(repository, props(true, 1500));
        LongTermMemoryItem.Snapshot snapshot =
                new LongTermMemoryItem.Snapshot(repository.listActiveItems("u1"));

        ReasoningInput once = middleware.inject(input(List.of(system("你是客服"), user("hi"))), snapshot);
        ReasoningInput twice = middleware.inject(once, snapshot);

        long blocks = twice.messages().stream().filter(UserMemoryMiddleware::isMemoryBlock).count();
        assertEquals(1, blocks, "记忆块只能有一个");
    }

    @Test
    @DisplayName("★ 记忆清空 ⇒ 把上一轮注入的块清掉（模型不该继续看着过期记忆）")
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
    @DisplayName("★ 记忆块的 name 是专用标记（用来识别与剔除）")
    void memoryBlockHasDedicatedName() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        repository.put("u1", "只接受电子发票");
        UserMemoryMiddleware middleware = middleware(repository, props(true, 1500));

        ReasoningInput out = middleware.inject(input(List.of(system("你是客服"), user("hi"))),
                new LongTermMemoryItem.Snapshot(repository.listActiveItems("u1")));

        assertEquals(LongTermMemoryBlock.NAME, out.messages().get(1).getName());
        assertEquals("__user_memory__", LongTermMemoryBlock.NAME);
    }
}
