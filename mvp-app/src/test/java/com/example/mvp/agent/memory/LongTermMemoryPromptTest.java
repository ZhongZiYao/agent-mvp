package com.example.mvp.agent.memory;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.example.mvp.identity.session.ChatMessage;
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

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 32 阶段四：<b>裁决提示词里的 JSON 示例必须本身合法</b>。
 *
 * <p><b>为什么单独钉这一条</b>：站 32 阶段四我给提示词加 {@code category} 字段时，
 * 把 JSON 示例的括号写错了（{@code category} 被放到了 {@code decisions} 数组<b>外面</b>）
 * ⇒ <b>示例本身是非法 JSON</b>。<br>
 * ⚠️ 功能测试<b>抓不到</b> —— 实测里模型理解语义、自己输出了正确的 JSON，所以「能学进去」；
 * 但模型一旦<b>照抄</b>这个示例，解析必然失败 ⇒ 整批学习作废。
 * ⇒ 这类 bug 只能靠「把示例当数据来校验」才抓得住。</p>
 */
class LongTermMemoryPromptTest {

    /** 捕获提示词的假模型。 */
    private static final class CapturingModel implements Model {
        private String lastPrompt = "";

        @Override
        public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools,
                                         GenerateOptions options) {
            if (!messages.isEmpty() && messages.get(messages.size() - 1).getTextContent() != null) {
                this.lastPrompt = messages.get(messages.size() - 1).getTextContent();
            }
            return Flux.just(ChatResponse.builder()
                    .content(List.of(TextBlock.builder().text("{\"decisions\":[],\"explanation\":\"x\"}").build()))
                    .build());
        }

        @Override
        public String getModelName() {
            return "capturing";
        }
    }

    @Test
    @DisplayName("★★ 提示词里的每个 JSON 示例都必须能被解析")
    void promptJsonExamplesAreValid() {
        CapturingModel model = new CapturingModel();
        List<ChatMessage> batch = new ArrayList<>();
        batch.add(new InMemoryChatMessageStoreFactory().user("记住我只要电子发票"));

        new LongTermMemoryJudge(model, new ObjectMapper()).judge(List.of(), batch, List.of(), 1500);

        String prompt = model.lastPrompt;
        ObjectMapper om = new ObjectMapper();
        int checked = 0;
        int cursor = 0;
        while (true) {
            int start = prompt.indexOf("{\"decisions\"", cursor);
            if (start < 0) {
                break;
            }
            int end = balanceEnd(prompt, start);
            String snippet = prompt.substring(start, end);
            try {
                om.readTree(snippet);
                checked++;
            } catch (Exception e) {
                throw new AssertionError("提示词里的 JSON 示例不是合法 JSON：" + snippet, e);
            }
            cursor = end;
        }
        assertTrue(checked > 0, "提示词里应当至少有一个 JSON 示例，实际没找到");
    }

    @Test
    @DisplayName("★★ 红线一必须带反例：「称呼偏好」是关于用户的事实，不是行为约定")
    void redLineHasCounterExample() {
        CapturingModel model = new CapturingModel();
        List<ChatMessage> batch = new ArrayList<>();
        batch.add(new InMemoryChatMessageStoreFactory().user("以后请叫我李工"));

        new LongTermMemoryJudge(model, new ObjectMapper()).judge(List.of(), batch, List.of(), 1500);

        String prompt = model.lastPrompt;
        // ★ 真机踩到：只写红线不写反例 ⇒ 裁决器把「以后请叫我李工」判成「行为约定」而不记
        //   ⇒ 而模型那轮只口头说「我已经记住了」、没调工具 ⇒ 这条事实两边都没记 ⇒ 真丢。
        assertTrue(prompt.contains("叫我李工"),
                "红线一必须给出「称呼偏好」这个反例，否则真机会漏记（实测丢过一条）");
        assertTrue(prompt.contains("关于用户是谁的稳定偏好") || prompt.contains("关于这个人的事实"),
                "反例要说清「关于用户是谁的偏好要记」，否则模型仍会当指令丢掉");
    }

    /** 从 start 处的 '{' 开始，找到括号平衡的那个 '}' 的位置（不含）。 */
    private static int balanceEnd(String text, int start) {
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return i + 1;
                }
            }
        }
        return text.length();
    }

    /** 造一条用户消息的小工具（免得引入测试夹具依赖）。 */
    private static final class InMemoryChatMessageStoreFactory {
        ChatMessage user(String content) {
            return ChatMessage.user("s1", "u1", content);
        }
    }
}
