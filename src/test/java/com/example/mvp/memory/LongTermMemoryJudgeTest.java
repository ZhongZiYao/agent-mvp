package com.example.mvp.memory;

import com.example.mvp.config.LongTermMemoryProperties;
import com.example.mvp.service.chatlog.ChatMessage;
import com.example.mvp.service.chatlog.ChatMessageStore;
import com.example.mvp.service.chatlog.InMemoryChatMessageStore;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 32 阶段二：<b>裁决器</b>（调模型判「什么值得记」）。
 *
 * <p>本类全部用假模型 ⇒ 不联网、不烧 token。</p>
 */
class LongTermMemoryJudgeTest {

    /** 假模型：返回预设的原文。 */
    private static final class ScriptedModel implements Model {
        private final String raw;
        private final String finishReason;

        ScriptedModel(String raw) {
            this(raw, "stop");
        }

        ScriptedModel(String raw, String finishReason) {
            this.raw = raw;
            this.finishReason = finishReason;
        }

        @Override
        public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools,
                                         GenerateOptions options) {
            ChatResponse.Builder builder = ChatResponse.builder()
                    .content(List.of(TextBlock.builder().text(raw).build()));
            if (finishReason != null) {
                builder.finishReason(finishReason);
            }
            return Flux.just(builder.build());
        }

        @Override
        public String getModelName() {
            return "scripted";
        }
    }

    private static LongTermMemoryJudge judge(ScriptedModel model) {
        return new LongTermMemoryJudge(model, new com.fasterxml.jackson.databind.ObjectMapper());
    }

    private static List<ChatMessage> batch() {
        List<ChatMessage> messages = new ArrayList<>();
        ChatMessage stored = new InMemoryChatMessageStore().append(
                ChatMessage.user("s1", "u1", "我买东西一直要电子发票"));
        messages.add(stored);
        return messages;
    }

    @Test
    @DisplayName("★ 正常解析：ADD 动作 + 说明")
    void parsesAddition() {
        String raw = "{\"decisions\":[{\"action\":\"ADD\",\"content\":\"只接受电子发票\"}],"
                + "\"explanation\":\"用户表达了长期偏好\"}";
        LongTermMemoryDecision.Judgement judgement = judge(new ScriptedModel(raw)).judge(
                List.of(), batch(), List.of(), 1500);
        assertEquals(1, judgement.decisions().size());
        assertEquals(LongTermMemoryDecision.Action.ADD, judgement.decisions().get(0).action());
        assertEquals("只接受电子发票", judgement.decisions().get(0).content());
        assertEquals("用户表达了长期偏好", judgement.explanation());
    }

    @Test
    @DisplayName("★ 剥掉 markdown 代码围栏（模型很爱加）")
    void stripsMarkdownFence() {
        String raw = "```json\n{\"decisions\":[{\"action\":\"ADD\",\"content\":\"只接受电子发票\"}],"
                + "\"explanation\":\"x\"}\n```";
        LongTermMemoryDecision.Judgement judgement = judge(new ScriptedModel(raw)).judge(
                List.of(), batch(), List.of(), 1500);
        assertEquals(1, judgement.decisions().size());
    }

    @Test
    @DisplayName("★ 没有值得记的 ⇒ 空 decisions 是合法结论")
    void acceptsEmptyDecisions() {
        String raw = "{\"decisions\":[],\"explanation\":\"没有值得长期记住的内容\"}";
        LongTermMemoryDecision.Judgement judgement = judge(new ScriptedModel(raw)).judge(
                List.of(), batch(), List.of(), 1500);
        assertTrue(judgement.decisions().isEmpty());
    }

    @Test
    @DisplayName("★ 模型没正常结束 ⇒ 判非法（半截 JSON 不能当裁决用）")
    void rejectsTruncatedOutput() {
        String raw = "{\"decisions\":[{\"action\":\"ADD\",\"content\":\"只接";
        assertThrows(IllegalStateException.class, () -> judge(new ScriptedModel(raw, "length")).judge(
                List.of(), batch(), List.of(), 1500));
    }

    @Test
    @DisplayName("★ 不是合法 JSON ⇒ 判非法")
    void rejectsMalformedJson() {
        assertThrows(IllegalStateException.class, () -> judge(new ScriptedModel("这不是 JSON")).judge(
                List.of(), batch(), List.of(), 1500));
    }

    @Test
    @DisplayName("★ UPDATE 缺 targetId ⇒ 判非法（不许猜要改哪一条）")
    void rejectsUpdateWithoutTarget() {
        String raw = "{\"decisions\":[{\"action\":\"UPDATE\",\"content\":\"新内容\"}],\"explanation\":\"x\"}";
        assertThrows(IllegalStateException.class, () -> judge(new ScriptedModel(raw)).judge(
                List.of(), batch(), List.of(), 1500));
    }

    @Test
    @DisplayName("★ 记忆正文落库前必须脱敏（记忆会进上下文）")
    void masksSensitiveContent() {
        String raw = "{\"decisions\":[{\"action\":\"ADD\",\"content\":\"我的手机号 13800138000\"}],"
                + "\"explanation\":\"x\"}";
        LongTermMemoryDecision.Judgement judgement = judge(new ScriptedModel(raw)).judge(
                List.of(), batch(), List.of(), 1500);
        String content = judgement.decisions().get(0).content();
        assertFalse(content.contains("13800138000"), "记忆里不该出现完整手机号，实际: " + content);
    }

    @Test
    @DisplayName("★ 分类：模型给的 category 被采纳")
    void parsesCategory() {
        String raw = "{\"decisions\":[{\"action\":\"ADD\",\"content\":\"我讨厌纸质发票\","
                + "\"category\":\"CONSTRAINT\"}],\"explanation\":\"x\"}";
        LongTermMemoryDecision.Judgement judgement = judge(new ScriptedModel(raw)).judge(
                List.of(), batch(), List.of(), 1500);
        assertEquals(LongTermMemoryItem.Category.CONSTRAINT, judgement.decisions().get(0).category());
    }

    @Test
    @DisplayName("★★ 规则兜底：模型判成偏好，但内容明显是身份 ⇒ 提升为身份")
    void rulePromotesToIdentity() {
        // 模型说 PREFERENCE，但内容命中身份标记词「我叫」⇒ 提升
        String raw = "{\"decisions\":[{\"action\":\"ADD\",\"content\":\"我叫张三\","
                + "\"category\":\"PREFERENCE\"}],\"explanation\":\"x\"}";
        LongTermMemoryDecision.Judgement judgement = judge(new ScriptedModel(raw)).judge(
                List.of(), batch(), List.of(), 1500);
        assertEquals(LongTermMemoryItem.Category.IDENTITY, judgement.decisions().get(0).category(),
                "规则只提升、不降级 —— 身份判错的后果更大");
    }

    @Test
    @DisplayName("★ 模型没给 category ⇒ 按规则兜底")
    void fallsBackToRule() {
        String raw = "{\"decisions\":[{\"action\":\"ADD\",\"content\":\"我不喜欢电话催收\"}],"
                + "\"explanation\":\"x\"}";
        LongTermMemoryDecision.Judgement judgement = judge(new ScriptedModel(raw)).judge(
                List.of(), batch(), List.of(), 1500);
        assertEquals(LongTermMemoryItem.Category.PREFERENCE, judgement.decisions().get(0).category());
    }

    @Test
    @DisplayName("★ 来源信息由服务端补（模型不填）")
    void serverFillsSourceInformation() {
        String raw = "{\"decisions\":[{\"action\":\"ADD\",\"content\":\"只接受电子发票\"}],\"explanation\":\"x\"}";
        List<ChatMessage> batch = batch();
        LongTermMemoryDecision.Judgement judgement = judge(new ScriptedModel(raw)).judge(
                List.of(), batch, List.of(), 1500);
        assertEquals(batch.get(batch.size() - 1).messageId(),
                judgement.decisions().get(0).sourceMessageId(),
                "来源消息号应由服务端按本批最后一条发言补齐");
    }
}
