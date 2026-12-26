package com.example.mvp.agent.middleware;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.TextBlockEndEvent;
import io.agentscope.core.middleware.AgentInput;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 16：<b>流式脱敏的「切分不变性」性质测试</b>。
 *
 * <h3>它守的不变量（业界踩过坑的那一条）</h3>
 * <p><b>一个流式过滤器是正确的，当且仅当它的输出不依赖于输入被怎样切块。</b>
 * 对任何切分方式，拼接后的流式输出必须与「一次性过滤整段文本」<b>逐字节相同</b>。</p>
 *
 * <p>这个缺陷在四个互不相关的 LLM 流式栈里被独立发现：
 * LiteLLM #41611、Mastra #23783、LangChain #35011、NeMo Guardrails #2375 ——
 * 症状都一样：<b>逐块扫描，跨块的敏感值原样漏出去</b>。
 * 根因不是「写得不好」，而是<b>没人把这条不变量写成断言</b>。</p>
 *
 * <p>本类就是那条断言：<b>用所有可能的切分方式跑一遍，逐字节比对</b>。</p>
 *
 * <h3>为什么站 3/4 的写法过不了这条测试</h3>
 * <p>站 3/4 是「整块缓冲、块结束才放出」：输出确实与整块脱敏一致，
 * 但它把「什么时候能看到字」全部推到了生成结束 ⇒ <b>打字机效果没了</b>。
 * 站 16 改成「尾部保持」：既保留流式，又必须继续满足这条不变量。</p>
 */
class RedactionStreamingInvariantTest {

    private static final String TEXT =
            "您好，您的手机号 13800138000 已登记。订单 SO202611250001 已发货，物流单号 SF1234567890。";

    /** 驱动一次流式脱敏，返回【放行出来的正文】（按到达顺序拼接）。 */
    private static String stream(List<String> chunks) {
        RedactionMiddleware middleware = new RedactionMiddleware();
        List<AgentEvent> events = new ArrayList<>();
        for (String chunk : chunks) {
            events.add(new TextBlockDeltaEvent("r1", "text", chunk));
        }
        events.add(new TextBlockEndEvent("r1", "text"));

        List<String> released = middleware.onAgent(null,
                        RuntimeContext.builder().userId("u1").sessionId("s1").build(),
                        new AgentInput(List.of()),
                        input -> Flux.fromIterable(events))
                .filter(e -> e instanceof TextBlockDeltaEvent)
                .map(e -> ((TextBlockDeltaEvent) e).getDelta())
                .collectList()
                .block();
        assertTrue(released != null, "应当拿到放行的正文");
        return String.join("", released);
    }

    @Test
    @DisplayName("站16-05：掩码必须保持长度（流式切分点依赖它 1:1 对应）")
    void maskPreservesLength() {
        String masked = RedactionMiddleware.mask(TEXT);
        assertEquals(TEXT.length(), masked.length(),
                "掩码改变了长度 ⇒ 脱敏前缀与原始前缀不再 1:1 ⇒ 流式切分点会错");
        assertTrue(masked.contains("138****8000"), "实际: " + masked);
        assertFalse(masked.contains("13800138000"), "原文手机号必须消失");
    }

    @Test
    @DisplayName("站16-06：★ 切分不变性 —— 任意切分下，拼接结果 == 整块脱敏（逐字节）")
    void outputIsIndependentOfChunking() {
        String expected = RedactionMiddleware.mask(TEXT);

        // ① 穷举所有「切一刀」的位置（含手机号被切成两半的每一个切点）
        for (int cut = 0; cut <= TEXT.length(); cut++) {
            List<String> chunks = List.of(TEXT.substring(0, cut), TEXT.substring(cut));
            assertEquals(expected, stream(chunks),
                    "在第 " + cut + " 个字符处切开，输出就变了 —— 这正是 LiteLLM/Mastra/LangChain 踩过的坑");
        }
    }

    @Test
    @DisplayName("站16-07：★ 切分不变性 —— 随机多块切分（200 组）同样逐字节一致")
    void outputIsIndependentOfRandomChunking() {
        String expected = RedactionMiddleware.mask(TEXT);
        Random random = new Random(20261208L);

        for (int trial = 0; trial < 200; trial++) {
            List<String> chunks = new ArrayList<>();
            int pos = 0;
            while (pos < TEXT.length()) {
                int size = 1 + random.nextInt(7);
                chunks.add(TEXT.substring(pos, Math.min(TEXT.length(), pos + size)));
                pos += size;
            }
            assertEquals(expected, stream(chunks), "第 " + trial + " 组随机切分下输出不一致");
        }
    }

    @Test
    @DisplayName("站16-08：★ 切分不变性 —— 逐字符切分（最坏情况）也一致")
    void outputIsIndependentOfPerCharacterChunking() {
        String expected = RedactionMiddleware.mask(TEXT);
        List<String> chunks = new ArrayList<>();
        for (int i = 0; i < TEXT.length(); i++) {
            chunks.add(String.valueOf(TEXT.charAt(i)));
        }
        assertEquals(expected, stream(chunks), "逐字符切分下输出不一致");
    }

    @Test
    @DisplayName("站16-10：★ 切分不变性 —— 同一段里两个手机号 + 贴在首尾边界，仍然逐字节一致")
    void multiplePhonesAndBoundaryPositionsStayInvariant() {
        // 两个手机号：一个在开头（紧贴边界）、一个在结尾；中间还有一段长文本
        String text = "13800138000 是您的手机号，订单 SO202611250001 已发货，"
                + "中间这段是为了把第二个手机号推到远离开头的地方，"
                + "另一个号码 13900139000 备用。";

        String expected = RedactionMiddleware.mask(text);
        assertTrue(expected.contains("138****8000"), "第一个手机号应被脱敏: " + expected);
        assertTrue(expected.contains("139****9000"), "第二个手机号应被脱敏: " + expected);
        assertFalse(expected.contains("13800138000"), "不得残留原号码: " + expected);
        assertFalse(expected.contains("13900139000"), "不得残留原号码: " + expected);

        // 穷举切一刀（含两个手机号各自被劈成两半的切点）
        for (int cut = 0; cut <= text.length(); cut++) {
            List<String> chunks = List.of(text.substring(0, cut), text.substring(cut));
            assertEquals(expected, stream(chunks),
                    "在第 " + cut + " 个字符处切开，两个手机号的输出就变了");
        }

        // 随机多块
        Random random = new Random(20261217L);
        for (int trial = 0; trial < 100; trial++) {
            List<String> chunks = new ArrayList<>();
            int pos = 0;
            while (pos < text.length()) {
                int size = 1 + random.nextInt(9);
                chunks.add(text.substring(pos, Math.min(text.length(), pos + size)));
                pos += size;
            }
            assertEquals(expected, stream(chunks), "第 " + trial + " 组随机切分下输出不一致");
        }
    }

    @Test
    @DisplayName("站16-09：打字机效果回来了 —— 正文不是最后一次性放出")
    void textIsReleasedIncrementally() {
        RedactionMiddleware middleware = new RedactionMiddleware();
        List<AgentEvent> events = new ArrayList<>();
        // 模拟框架逐字吐 delta
        for (int i = 0; i < TEXT.length(); i++) {
            events.add(new TextBlockDeltaEvent("r1", "text", String.valueOf(TEXT.charAt(i))));
        }
        events.add(new TextBlockEndEvent("r1", "text"));

        List<String> released = middleware.onAgent(null,
                        RuntimeContext.builder().userId("u1").sessionId("s1").build(),
                        new AgentInput(List.of()),
                        input -> Flux.fromIterable(events))
                .filter(e -> e instanceof TextBlockDeltaEvent)
                .map(e -> ((TextBlockDeltaEvent) e).getDelta())
                .collectList()
                .block();

        assertTrue(released != null && released.size() > 1,
                "应当分多次放行（打字机效果），实际放行了 " + (released == null ? 0 : released.size()) + " 次");
        assertTrue(released.get(0).length() < TEXT.length(),
                "第一次放行的应当只是一部分正文，而不是整段 —— 否则打字机效果仍然没有");
    }
}
