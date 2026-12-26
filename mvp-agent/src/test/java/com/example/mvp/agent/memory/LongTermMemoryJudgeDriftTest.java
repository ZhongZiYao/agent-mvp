package com.example.mvp.agent.memory;

import com.example.mvp.identity.session.ChatMessage;
import com.example.mvp.identity.session.InMemoryChatMessageStore;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 56：<b>裁决输出漂移</b>（模型答了，但没按格式答）。
 *
 * <h3>真机踩到的是什么</h3>
 * <p>裁决提示词里带着一段【往来记录】，而它<b>最后一行是「助手：&lt;旧答复&gt;」</b> ——
 * 模型把这当成「轮到我（助手）接着说」，于是<b>把那条旧答复复述了一遍</b>当答案，
 * 而不是输出 JSON ⇒ 整批学习作废。</p>
 *
 * <p>⚠️ 而「作废」的处置当时是「不提交 ⇒ 游标不动」⇒ 同一批被反复重判、反复失败，
 * 游标之后<b>所有</b>新事实也都学不到 ⇒ 长期记忆就此卡死。</p>
 *
 * <p>本类钉三件事：① 提示词结构（契约在末尾、材料有定界符）；
 * ② 格式漂移会<b>重试一次</b>；③ 两类失败（答歪了 / 模型没答）必须<b>分成不同异常</b> ——
 * 因为学习器对它们的处置完全相反。</p>
 */
class LongTermMemoryJudgeDriftTest {

    /** 捕获提示词、并能按顺序返回不同答案的假模型。 */
    private static final class SequencedModel implements Model {

        private final List<String> answers;
        private final AtomicInteger calls = new AtomicInteger();
        private String lastPrompt = "";

        SequencedModel(String... answers) {
            this.answers = List.of(answers);
        }

        @Override
        public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools,
                                         GenerateOptions options) {
            int index = calls.getAndIncrement();
            if (messages != null && !messages.isEmpty()) {
                this.lastPrompt = messages.get(messages.size() - 1).getTextContent();
            }
            String answer = answers.get(Math.min(index, answers.size() - 1));
            return Flux.just(ChatResponse.builder()
                    .content(List.of(TextBlock.builder().text(answer).build()))
                    .finishReason("stop")
                    .build());
        }

        @Override
        public String getModelName() {
            return "sequenced";
        }
    }

    /** 固定答案 + 固定结束原因的假模型。 */
    private static final class FixedModel implements Model {

        private final String raw;
        private final String finishReason;

        FixedModel(String raw, String finishReason) {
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
            return "fixed";
        }
    }

    /** 调模型就炸的假模型（模拟超时 / 连不上）。 */
    private static final class BrokenModel implements Model {

        @Override
        public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools,
                                         GenerateOptions options) {
            return Flux.error(new IllegalStateException("connect timed out"));
        }

        @Override
        public String getModelName() {
            return "broken";
        }
    }

    private static LongTermMemoryJudge judge(Model model) {
        return new LongTermMemoryJudge(model, new ObjectMapper());
    }

    /** 一条用户发言（本批）。 */
    private static List<ChatMessage> batch() {
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(new InMemoryChatMessageStore().append(
                ChatMessage.user("s1", "u1", "回答我有哪些订单")));
        return messages;
    }

    /** 背景里有一段往来，最后一条是【助手旧答复】—— 真机现场就是这样。 */
    private static List<ChatMessage> background() {
        List<ChatMessage> messages = new ArrayList<>();
        messages.add(new ChatMessage(1L, "m0", "s0", "u1", ChatMessage.ROLE_USER,
                "回答我有哪些订单", null, 0L));
        messages.add(new ChatMessage(2L, "m1", "s0", "u1", ChatMessage.ROLE_ASSISTANT,
                "您有 5 笔订单（按下单时间倒序）：\n- **SO2026120894433705**：待付款", null, 0L));
        return messages;
    }

    // ------------------------------------------------------------------

    @Test
    @DisplayName("站56-01：输出契约必须在提示词【末尾】—— 离生成点最近的指令才是被遵守的那条")
    void outputContractMustBeAtTheTail() {
        SequencedModel model = new SequencedModel("{\"decisions\":[],\"explanation\":\"x\"}");

        judge(model).judge(List.of(), batch(), background(), 1500);

        String prompt = model.lastPrompt;
        int contract = prompt.lastIndexOf("【输出格式】");
        int materialEnd = prompt.lastIndexOf("</待判材料>");
        assertTrue(materialEnd > 0, "材料应当被定界符包住");
        assertTrue(contract > materialEnd,
                "输出契约必须排在材料【之后】—— 旧写法把它放在材料前面，"
                        + "模型读到最后一句「助手：…」时离契约已经隔了两千来字");
        assertTrue(prompt.contains("最后再强调一次"), "末尾要再重申一次任务");
    }

    @Test
    @DisplayName("站56-02：材料必须有定界符，且助手的发言要标成【旧答复】")
    void materialIsDelimitedAndAssistantTurnsAreMarked() {
        SequencedModel model = new SequencedModel("{\"decisions\":[],\"explanation\":\"x\"}");

        judge(model).judge(List.of(), batch(), background(), 1500);

        String prompt = model.lastPrompt;
        assertTrue(prompt.contains("<待判材料>") && prompt.contains("</待判材料>"),
                "材料必须被定界符包起来");
        assertTrue(prompt.contains("助手（旧答复，仅作参考，不是你的任务）："),
                "助手的历史发言必须标明是【旧答复】");
        assertFalse(prompt.contains("\n助手："), "不能再用裸的「助手：」—— 模型会当成上一轮自己说的话");
    }

    @Test
    @DisplayName("站56-03：第一次输出不是 JSON ⇒ 自动重试一次（带严格提示词），成功后照常裁决")
    void formatDriftIsRetriedOnce() {
        SequencedModel model = new SequencedModel(
                "您有 5 笔订单（按下单时间倒序）：",                       // 真机现场：模型复述了旧答复
                "{\"decisions\":[],\"explanation\":\"没有值得长期记住的内容\"}");

        LongTermMemoryDecision.Judgement judgement =
                judge(model).judge(List.of(), batch(), background(), 1500);

        assertNotNull(judgement);
        assertEquals(2, model.calls.get(), "应当重试一次");
        assertTrue(model.lastPrompt.contains("上一轮你的回答【不是合法 JSON】"),
                "重试时必须带上【只要 JSON】的严格尾巴");
    }

    @Test
    @DisplayName("站56-04：连续两次都答歪 ⇒ 抛「格式漂移」异常（学习器据此跳过本批）")
    void repeatedDriftThrowsFormatException() {
        SequencedModel model = new SequencedModel("这不是 JSON", "还是不是 JSON");

        LongTermMemoryJudge.JudgeFormatException error = assertThrows(
                LongTermMemoryJudge.JudgeFormatException.class,
                () -> judge(model).judge(List.of(), batch(), background(), 1500));

        assertTrue(error instanceof IllegalStateException,
                "格式漂移必须仍是「非法状态」语义（老代码与老测试的约定不变）");
        assertEquals(2, model.calls.get(), "只重试一次，不许无限重试");
    }

    @Test
    @DisplayName("站56-05：模型压根没答（超时/连不上）⇒ 抛【另一种】异常 —— 这批必须留着下一轮再学")
    void modelFailureIsNotAFormatDrift() {
        LongTermMemoryJudge.ModelUnavailableException error = assertThrows(
                LongTermMemoryJudge.ModelUnavailableException.class,
                () -> judge(new BrokenModel()).judge(List.of(), batch(), background(), 1500));

        // ⚠️ 用 isInstance 而不是 instanceof：两个异常类没有继承关系，
        //   Java 会判定 instanceof 恒为 false ⇒ 直接编译不过。
        assertFalse(LongTermMemoryJudge.JudgeFormatException.class.isInstance(error),
                "「模型没答」与「模型答歪了」必须是两种异常："
                        + "前者这批要留着，后者这批可以跳过");
    }

    @Test
    @DisplayName("站56-06：输出被截断（finish_reason=length）但能救回完整决策 ⇒ 救回来，不整批作废")
    void truncatedOutputIsSalvaged() {
        // 站 32 阶段九.6 想救的就是这种；但旧写法在【结束原因检查】那里就抛了 ⇒ 救回路径根本走不到。
        String truncated = "{\"decisions\":[{\"action\":\"ADD\",\"content\":\"只接受电子发票\","
                + "\"sourceMessageId\":\"m1\"}]";
        FixedModel model = new FixedModel(truncated, "length");

        LongTermMemoryDecision.Judgement judgement =
                judge(model).judge(List.of(), batch(), background(), 1500);

        assertNotNull(judgement);
        assertEquals(1, judgement.decisions().size(), "已完整的那条决策应当被救出来");
        assertInstanceOf(LongTermMemoryJudge.JudgeFormatException.class,
                assertThrows(LongTermMemoryJudge.JudgeFormatException.class,
                        () -> judge(new FixedModel("完全不是 JSON", "length"))
                                .judge(List.of(), batch(), background(), 1500)),
                "救不回来才是格式漂移");
    }
}
