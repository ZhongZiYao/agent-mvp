package com.example.mvp.agent.tool;

import com.example.mvp.config.LongTermMemoryProperties;
import com.example.mvp.memory.InMemoryLongTermMemoryRepository;
import com.example.mvp.memory.LongTermMemoryItem;
import io.agentscope.core.agent.RuntimeContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 32 阶段五：<b>「记住这件事」工具</b>。
 *
 * <p>本类钉住七件事，最要紧的是前两条：
 * <b>开关关着时必须如实说「未保存」</b> —— 否则模型会对用户说「已记住」而其实没记。</p>
 */
class RememberMemoryToolTest {

    private static LongTermMemoryProperties props(boolean enabled) {
        return new LongTermMemoryProperties(enabled, 3, 1500, 50, 20, 3, 2, 0.2, 90, true);
    }

    private static RuntimeContext ctx(String userId) {
        return RuntimeContext.builder().userId(userId).sessionId("s1").build();
    }

    @Test
    @DisplayName("★ 总开关关 ⇒ 如实说「未启用」，一条都不写")
    void disabledGloballyWritesNothing() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        RememberMemoryTool tool = new RememberMemoryTool(repository, props(false));

        String result = tool.rememberMemory("只接受电子发票", null, ctx("u1"));

        assertTrue(result.contains("未保存"), "必须如实说未保存，实际: " + result);
        assertTrue(repository.contentsByUser().isEmpty());
    }

    @Test
    @DisplayName("★ 用户关了记忆 ⇒ 如实说「未保存」，一条都不写")
    void disabledByUserWritesNothing() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        repository.saveConsent("u1", false);
        RememberMemoryTool tool = new RememberMemoryTool(repository, props(true));

        String result = tool.rememberMemory("只接受电子发票", null, ctx("u1"));

        assertTrue(result.contains("未保存"), "必须如实说未保存，实际: " + result);
        assertTrue(repository.contentsByUser().isEmpty());
    }

    @Test
    @DisplayName("★ 正常路径 ⇒ 立刻入库，且分类正确")
    void writesImmediately() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        RememberMemoryTool tool = new RememberMemoryTool(repository, props(true));

        String result = tool.rememberMemory("只接受电子发票", "PREFERENCE", ctx("u1"));

        assertTrue(result.contains("已保存成功"), "实际: " + result);
        // ★ 工具返回会被模型看到 ⇒ 必须写明「不要照抄」，否则模型会照抄机器口吻给用户
        assertTrue(result.contains("不要照抄"), "返回值必须提示模型不要照抄，实际: " + result);
        assertEquals(List.of("只接受电子发票"), repository.contentsByUser().get("u1"));
        List<LongTermMemoryItem> items = repository.listActiveItems("u1");
        assertEquals(LongTermMemoryItem.Category.PREFERENCE, items.get(0).category());
    }

    @Test
    @DisplayName("★ 内容脱敏后再入库（记忆会进上下文 ⇒ 不能带完整手机号）")
    void masksBeforePersisting() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        RememberMemoryTool tool = new RememberMemoryTool(repository, props(true));

        tool.rememberMemory("我的手机号是 13800138000", null, ctx("u1"));

        String stored = repository.contentsByUser().get("u1").get(0);
        assertFalse(stored.contains("13800138000"), "记忆里不该有完整手机号，实际: " + stored);
    }

    @Test
    @DisplayName("★ 规则兜底：内容是身份句 ⇒ 提升为 IDENTITY（哪怕模型说 PREFERENCE）")
    void promotesToIdentityByRule() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        RememberMemoryTool tool = new RememberMemoryTool(repository, props(true));

        tool.rememberMemory("我叫张三", "PREFERENCE", ctx("u1"));

        assertEquals(LongTermMemoryItem.Category.IDENTITY,
                repository.listActiveItems("u1").get(0).category());
    }

    @Test
    @DisplayName("★ 重复记忆 ⇒ 如实说「已经记着了」，不重复写")
    void detectsDuplicate() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        RememberMemoryTool tool = new RememberMemoryTool(repository, props(true));

        tool.rememberMemory("只接受电子发票", null, ctx("u1"));
        String second = tool.rememberMemory("只接受电子发票", null, ctx("u1"));

        assertTrue(second.contains("已经"), "实际: " + second);
        assertEquals(1, repository.contentsByUser().get("u1").size());
    }

    @Test
    @DisplayName("★ 容量装不下 ⇒ 如实说「未保存」，不塞半截进去")
    void rejectsWhenOverCapacity() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        // 上限压到很小 ⇒ 必然装不下
        LongTermMemoryProperties tiny = new LongTermMemoryProperties(true, 3, 60, 50, 20, 3, 2, 0.2, 90, true);
        RememberMemoryTool tool = new RememberMemoryTool(repository, tiny);

        String result = tool.rememberMemory("这是一条非常非常长的记忆内容用来撑爆容量上限", null, ctx("u1"));

        assertTrue(result.contains("未保存"), "实际: " + result);
        assertTrue(repository.contentsByUser().isEmpty());
    }

    @Test
    @DisplayName("★ 没有身份 ⇒ 如实说「未保存」，不猜用户是谁")
    void refusesWithoutIdentity() {
        InMemoryLongTermMemoryRepository repository = new InMemoryLongTermMemoryRepository();
        RememberMemoryTool tool = new RememberMemoryTool(repository, props(true));

        String result = tool.rememberMemory("只接受电子发票", null, ctx(null));

        assertTrue(result.contains("未保存"), "实际: " + result);
        assertTrue(repository.contentsByUser().isEmpty());
    }
}
