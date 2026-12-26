package com.example.mvp.agent.context;

import com.example.mvp.agent.config.MemoryProperties;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 32 阶段一：<b>工具结果裁剪器</b>（对齐参考实现的 {@code AgentContextTrimmer}）。
 *
 * <p>本类钉住七件事：① 只裁【老】的工具结果；② 占位带「原长/原入参/可重新调用」；
 * ③ 配对 id 不丢；④ 消息条数不变；⑤ 非白名单工具不裁；⑥ 已裁过的块不重复裁；
 * ⑦ 未过门不动。</p>
 */
class AgentContextTrimmerTest {

    /** 一条工具结果的正文长度（够大，能顶过裁剪门）。 */
    private static final int BODY_CHARS = 800;

    private static MemoryProperties props(int window) {
        return new MemoryProperties(false, null, null, null, null, window,
                null, null, null, null, null, null);
    }

    private static MemoryProperties props(int window, List<String> evictable) {
        return new MemoryProperties(false, null, null, null, null, window,
                null, null, null, null, evictable, null);
    }

    // ── 消息构造 ───────────────────────────────────────────────

    private static Msg user(String text) {
        return Msg.builder().role(MsgRole.USER).textContent(text).build();
    }

    private static Msg assistantText(String text) {
        return Msg.builder().role(MsgRole.ASSISTANT).textContent(text).build();
    }

    private static Msg assistantToolUse(String id, String tool, String query) {
        return Msg.builder()
                .role(MsgRole.ASSISTANT)
                .content(List.of(ToolUseBlock.builder()
                        .id(id)
                        .name(tool)
                        .input(Map.of("query", query))
                        .build()))
                .build();
    }

    private static Msg toolResult(String id, String tool, String body) {
        return Msg.builder()
                .role(MsgRole.TOOL)
                .content(List.of(ToolResultBlock.builder()
                        .id(id)
                        .name(tool)
                        .output(TextBlock.builder().text(body).build())
                        .build()))
                .build();
    }

    /**
     * 构造一段「N 个工具循环 + 一条当前轮用户消息」的上下文。
     *
     * <p>★ 为什么要 3 个以上的循环：裁剪器保护「最近 2 个已闭合循环」，
     * 只有 1~2 个循环时全在保护范围内 ⇒ 什么都不会被裁。</p>
     */
    private static List<Msg> conversation(int cycles, String tool) {
        List<Msg> messages = new ArrayList<>();
        for (int i = 1; i <= cycles; i++) {
            messages.add(user("问题" + i));
            messages.add(assistantToolUse("call_" + i, tool, "问题" + i));
            messages.add(toolResult("call_" + i, tool, "结".repeat(BODY_CHARS)));
            messages.add(assistantText("答复" + i));
        }
        messages.add(user("当前轮的问题"));
        return messages;
    }

    private static ToolResultBlock resultOf(Msg msg) {
        return msg.getContentBlocks(ToolResultBlock.class).get(0);
    }

    // ── 用例 ───────────────────────────────────────────────────

    @Test
    @DisplayName("★ 只裁【老】的工具结果：最近 2 个已闭合循环受保护")
    void trimsOnlyOldToolResults() {
        List<Msg> messages = conversation(3, "search_policy");
        AgentContextTrimmer trimmer = new AgentContextTrimmer(props(1000));

        AgentContextTrimmer.TrimResult result = trimmer.trimInPlace(messages);

        assertTrue(result.changed(), "3 个循环、800 字一条 ⇒ 应该有可裁的老结果");
        // 第 1 个循环的工具结果被裁
        String oldest = resultOf(messages.get(2)).getOutput().get(0) instanceof TextBlock t ? t.getText() : "";
        assertTrue(oldest.startsWith(AgentContextTrimmer.EVICTED_PREFIX),
                "最老的那条工具结果应被换成占位，实际: " + oldest);
        // 第 2、3 个循环的工具结果不动
        assertFalse(textOf(resultOf(messages.get(6))).startsWith(AgentContextTrimmer.EVICTED_PREFIX),
                "次新的工具结果受保护，不该被裁");
        assertFalse(textOf(resultOf(messages.get(10))).startsWith(AgentContextTrimmer.EVICTED_PREFIX),
                "最新的工具结果受保护，不该被裁");
    }

    @Test
    @DisplayName("★ 占位带【原长 + 原入参 + 可重新调用】—— 否则模型会以为那次查询没结果")
    void placeholderCarriesOriginAndHint() {
        List<Msg> messages = conversation(3, "search_policy");
        AgentContextTrimmer trimmer = new AgentContextTrimmer(props(1000));

        trimmer.trimInPlace(messages);

        String placeholder = textOf(resultOf(messages.get(2)));
        assertTrue(placeholder.contains("原长 " + BODY_CHARS + " 字符"),
                "占位必须写清原文多长，实际: " + placeholder);
        assertTrue(placeholder.contains("原入参 {query=问题1}"),
                "占位必须写清当时查的是什么，实际: " + placeholder);
        assertTrue(placeholder.contains("需要时可重新调用"),
                "占位必须告诉模型还能重新取，实际: " + placeholder);
    }

    @Test
    @DisplayName("★ 配对 id 不丢：tool_result.id 仍是 call_1（否则下一轮变成「有调用没结果」）")
    void keepsPairingId() {
        List<Msg> messages = conversation(3, "search_policy");
        AgentContextTrimmer trimmer = new AgentContextTrimmer(props(1000));

        trimmer.trimInPlace(messages);

        assertEquals("call_1", resultOf(messages.get(2)).getId());
        assertEquals("search_policy", resultOf(messages.get(2)).getName());
        // 对应的 tool_use 仍然在上下文里
        assertEquals("call_1", messages.get(1).getContentBlocks(ToolUseBlock.class).get(0).getId());
    }

    @Test
    @DisplayName("★ 消息条数不变（只换正文，不删消息）")
    void doesNotChangeMessageCount() {
        List<Msg> messages = conversation(3, "search_policy");
        int before = messages.size();
        AgentContextTrimmer trimmer = new AgentContextTrimmer(props(1000));

        trimmer.trimInPlace(messages);

        assertEquals(before, messages.size());
    }

    @Test
    @DisplayName("★ 非白名单工具不裁（不可重新获取的事实不能丢）")
    void doesNotTrimNonEvictableTools() {
        List<Msg> messages = conversation(3, "query_order_status");
        AgentContextTrimmer trimmer = new AgentContextTrimmer(props(1000));

        AgentContextTrimmer.TrimResult result = trimmer.trimInPlace(messages);

        assertFalse(result.changed(), "订单状态不在白名单里，不该被裁");
        assertFalse(textOf(resultOf(messages.get(2))).startsWith(AgentContextTrimmer.EVICTED_PREFIX));
    }

    @Test
    @DisplayName("★ 已裁过的块不重复裁（裁剪每轮都会再看一次同一段上下文）")
    void doesNotTrimTwice() {
        List<Msg> messages = conversation(3, "search_policy");
        AgentContextTrimmer trimmer = new AgentContextTrimmer(props(1000));

        trimmer.trimInPlace(messages);
        int afterFirst = AgentContextChars.total(messages);
        AgentContextTrimmer.TrimResult second = trimmer.trimInPlace(messages);

        assertFalse(second.changed(), "已裁过的块不该被再裁一次");
        assertEquals(afterFirst, AgentContextChars.total(messages), "总量不该再变");
    }

    @Test
    @DisplayName("★ 未过裁剪门不动（也不该有副作用）")
    void leavesContextAloneBelowTheGate() {
        List<Msg> messages = conversation(1, "search_policy");
        int before = AgentContextChars.total(messages);
        AgentContextTrimmer trimmer = new AgentContextTrimmer(props(100_000));

        AgentContextTrimmer.TrimResult result = trimmer.trimInPlace(messages);

        assertFalse(result.changed());
        assertEquals(before, AgentContextChars.total(messages));
    }

    @Test
    @DisplayName("★ 只有 1~2 个循环时全在保护范围内 ⇒ 一条都不裁")
    void protectsRecentCycles() {
        List<Msg> messages = conversation(2, "search_policy");
        AgentContextTrimmer trimmer = new AgentContextTrimmer(props(1000));

        AgentContextTrimmer.TrimResult result = trimmer.trimInPlace(messages);

        assertFalse(result.changed(), "最近 2 个已闭合循环受保护，不该有可裁项");
    }

    private static String textOf(ToolResultBlock block) {
        return block.getOutput().get(0) instanceof TextBlock text ? text.getText() : "";
    }
}
