package com.example.mvp.agent.memory;

import com.example.mvp.agent.config.LongTermMemoryProperties;
import com.example.mvp.identity.session.ChatMessage;
import com.example.mvp.identity.session.ChatMessageStore;
import com.example.mvp.identity.session.InMemoryChatMessageStore;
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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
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

    /** 造 n 条已落库的用户发言（各有自己的业务消息号）。 */
    private static List<ChatMessage> batchOf(int n) {
        List<ChatMessage> messages = new ArrayList<>();
        InMemoryChatMessageStore store = new InMemoryChatMessageStore();
        for (int i = 0; i < n; i++) {
            messages.add(store.append(ChatMessage.user("s1", "u1", "第 " + i + " 条发言")));
        }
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
    @DisplayName("★ 输出里的未知字段被忽略（分类字段已下线，模型若仍给也不报错）")
    void ignoresUnknownFields() {
        String raw = "{\"decisions\":[{\"action\":\"ADD\",\"content\":\"只接受电子发票\","
                + "\"category\":\"PREFERENCE\"}],\"explanation\":\"x\"}";
        LongTermMemoryDecision.Judgement judgement = judge(new ScriptedModel(raw)).judge(
                List.of(), batch(), List.of(), 1500);
        assertEquals(1, judgement.decisions().size());
        assertEquals("只接受电子发票", judgement.decisions().get(0).content());
    }



    @Test
    @DisplayName("★★ 模型选的来源消息号属于本批 ⇒ 用它（并取那条消息的表达时间）")
    void usesModelChosenSourceMessageId() {
        List<ChatMessage> batch = batchOf(3);
        String wanted = batch.get(0).messageId();
        String raw = "{\"decisions\":[{\"action\":\"ADD\",\"content\":\"只接受电子发票\","
                + "\"sourceMessageId\":\"" + wanted + "\"}],\"explanation\":\"x\"}";

        LongTermMemoryDecision.Judgement judgement = judge(new ScriptedModel(raw)).judge(
                List.of(), batch, List.of(), 1500);

        assertEquals(wanted, judgement.decisions().get(0).sourceMessageId(),
                "来源消息号应当用模型选的那一条");
        assertNotNull(judgement.decisions().get(0).expressedAt(), "表达时间应当取那条消息的入库时间");
    }

    @Test
    @DisplayName("★★ 来源不再统一填「本批最后一条」（那是一批多条消息时的错位来源）")
    void sourceIsNotAlwaysTheLastMessage() {
        List<ChatMessage> batch = batchOf(3);
        String wanted = batch.get(0).messageId();
        String raw = "{\"decisions\":[{\"action\":\"ADD\",\"content\":\"只接受电子发票\","
                + "\"sourceMessageId\":\"" + wanted + "\"}],\"explanation\":\"x\"}";

        LongTermMemoryDecision.Judgement judgement = judge(new ScriptedModel(raw)).judge(
                List.of(), batch, List.of(), 1500);

        assertEquals(wanted, judgement.decisions().get(0).sourceMessageId());
        assertNotEquals(batch.get(batch.size() - 1).messageId(),
                judgement.decisions().get(0).sourceMessageId(),
                "★ 来源不能是「本批最后一条」—— 那会让一批里的所有记忆都指向同一句不相干的话");
    }

    @Test
    @DisplayName("★ 模型指的来源不在本批 ⇒ 来源留空，但事实照记（宁可多记也不能漏记）")
    void rejectsForeignSourceButKeepsTheFact() {
        List<ChatMessage> batch = batchOf(3);
        String raw = "{\"decisions\":[{\"action\":\"ADD\",\"content\":\"只接受电子发票\","
                + "\"sourceMessageId\":\"m-not-in-batch\"}],\"explanation\":\"x\"}";

        LongTermMemoryDecision.Judgement judgement = judge(new ScriptedModel(raw)).judge(
                List.of(), batch, List.of(), 1500);

        assertEquals(1, judgement.decisions().size(), "这条事实不该被整批丢弃");
        assertNull(judgement.decisions().get(0).sourceMessageId(),
                "校验不过的来源不能写进去（宁可来源为空，也不能写错）");
        assertEquals("只接受电子发票", judgement.decisions().get(0).content(),
                "★ 事实本身必须保留 —— 丢事实就是漏记");
    }

    @Test
    @DisplayName("★ 输出被截断 ⇒ 已完整的决策照常落库（不能因为少个右括号就丢掉整批）")
    void salvagesCompleteDecisionsFromTruncatedOutput() {
        List<ChatMessage> batch = batchOf(2);
        // 第二条没写完（缺 } 和 ]）⇒ 整段 JSON 非法 ⇒ 旧实现会整批丢掉
        String raw = "{\"decisions\":[{\"action\":\"ADD\",\"content\":\"只接受电子发票\","
                + "\"sourceMessageId\":\"" + batch.get(0).messageId() + "\"},"
                + "{\"action\":\"ADD\",\"content\":\"收货地址在杭州\",\"sourceMessageId\":\""
                + batch.get(1).messageId() + "\"";

        LongTermMemoryDecision.Judgement judgement = judge(new ScriptedModel(raw)).judge(
                List.of(), batch, List.of(), 1500);

        assertEquals(1, judgement.decisions().size(), "只有第一条写完了 ⇒ 只救它");
        assertEquals("只接受电子发票", judgement.decisions().get(0).content(),
                "★ 已经完整的那条必须保住 —— 丢掉就是漏记");
        assertEquals(batch.get(0).messageId(), judgement.decisions().get(0).sourceMessageId(),
                "救出来的决策照样要带正确的来源");
    }

    @Test
    @DisplayName("★ 模型没给 sourceMessageId ⇒ 来源留空（不再回退成「本批最后一条」）")
    void missingSourceMessageIdLeavesSourceEmpty() {
        List<ChatMessage> batch = batchOf(3);
        String raw = "{\"decisions\":[{\"action\":\"ADD\",\"content\":\"只接受电子发票\"}],\"explanation\":\"x\"}";

        LongTermMemoryDecision.Judgement judgement = judge(new ScriptedModel(raw)).judge(
                List.of(), batch, List.of(), 1500);

        assertNull(judgement.decisions().get(0).sourceMessageId(),
                "没有可信来源就别写来源；回退成「本批最后一条」等于写错");
    }
}
