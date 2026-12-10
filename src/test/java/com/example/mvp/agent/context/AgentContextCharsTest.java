package com.example.mvp.agent.context;

import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ThinkingBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 32 阶段一：<b>上下文体量口径</b>。
 *
 * <p>本类钉住的是一个<b>曾经不存在的东西</b>：改造前的「上下文总字符数」只数文本块，
 * 而工具结果正文根本不在文本块里 ⇒ <b>最占地方的那部分上下文没有被计量</b>。</p>
 */
class AgentContextCharsTest {

    @Test
    @DisplayName("★ 文本块按正文字符数计")
    void countsTextBlocks() {
        Msg msg = Msg.builder().role(MsgRole.USER).textContent("退款多久到账？").build();
        assertEquals(7, AgentContextChars.of(msg));
        assertEquals(7, AgentContextChars.total(List.of(msg)));
    }

    @Test
    @DisplayName("★ 思考块按思考文本字符数计（改造前完全不计）")
    void countsThinkingBlocks() {
        Msg msg = Msg.builder()
                .role(MsgRole.ASSISTANT)
                .content(List.of(ThinkingBlock.builder().thinking("用户问的是退款时效").build()))
                .build();
        assertEquals(9, AgentContextChars.of(msg));
    }

    @Test
    @DisplayName("★ 工具调用块按【工具名 + 入参】计（改造前完全不计）")
    void countsToolUseBlocks() {
        Msg msg = Msg.builder()
                .role(MsgRole.ASSISTANT)
                .content(List.of(ToolUseBlock.builder()
                        .id("call_1")
                        .name("search_policy")
                        .input(Map.of("query", "退款多久到账"))
                        .build()))
                .build();
        // name(13) + input.toString().length()
        assertEquals(13 + "{query=退款多久到账}".length(), AgentContextChars.of(msg));
    }

    @Test
    @DisplayName("★ 工具结果块按 output 递归计 —— 这正是改造前漏掉的那一大块")
    void countsToolResultBlocks() {
        String body = "检索到 3 条平台政策：退款申请通过后 1-3 个工作日到账……".repeat(10);
        Msg msg = Msg.builder()
                .role(MsgRole.TOOL)
                .content(List.of(ToolResultBlock.builder()
                        .id("call_1")
                        .name("search_policy")
                        .output(TextBlock.builder().text(body).build())
                        .build()))
                .build();

        assertEquals(body.length(), AgentContextChars.of(msg));
        // ★ 改造前的口径（getTextContent）对这条消息返回空串 ⇒ 计量为 0
        assertEquals("", msg.getTextContent(), "工具结果不在文本块里");
        assertTrue(AgentContextChars.of(msg) > 0, "新口径必须看得见工具结果正文");
    }

    @Test
    @DisplayName("★ 改造前的口径与新口径的差额，就是「之前漏算了多少」")
    void oldMeterUnderCountsTheToolPayload() {
        String body = "x".repeat(400);
        Msg toolMsg = Msg.builder()
                .role(MsgRole.TOOL)
                .content(List.of(ToolResultBlock.builder()
                        .id("call_1")
                        .name("search_policy")
                        .output(TextBlock.builder().text(body).build())
                        .build()))
                .build();

        int old = toolMsg.getTextContent() == null ? 0 : toolMsg.getTextContent().length();
        int now = AgentContextChars.of(toolMsg);
        assertEquals(0, old, "旧口径对工具结果计为 0");
        assertEquals(400, now, "新口径必须把工具结果正文算进去");
    }

    @Test
    @DisplayName("★ 空/null 输入不炸")
    void handlesEmptyInput() {
        assertEquals(0, AgentContextChars.total(null));
        assertEquals(0, AgentContextChars.total(List.of()));
        assertEquals(0, AgentContextChars.of(null));
    }
}
