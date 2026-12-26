package com.example.mvp.agent.middleware;

import com.example.mvp.agent.MvpGovernanceAssembler;
import com.example.mvp.agent.MvpTestFixtures;
import com.example.mvp.agent.config.GuardProperties;
import com.example.mvp.agent.config.SensitiveWordProperties;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 55：<b>装配链级</b>验证 —— 敏感词拦截在真实链路上真的生效。
 *
 * <p>单件测试证明的是「这段逻辑对」；本测试走完整装配链
 * （{@code MvpGovernanceAssembler.applyTo} + 假模型），证明的是
 * 「<b>接线也对</b>」：</p>
 * <ul>
 *   <li>治理件真的挂上了（漏挂不会报错，只会让合规形同虚设）；</li>
 *   <li>它挂在了<b>正确的位置</b>（审计留痕里记的是拦下之后的版本）；</li>
 *   <li>与脱敏件<b>共存</b>（两件事都生效，互不打架）。</li>
 * </ul>
 */
class SensitiveWordChainTest {

    private static final String BLOCK_WORD = "代开发票";
    private static final String MASK_WORD = "加微信";
    private static final String PHONE = "13800138000";
    private static final String MASKED_PHONE = "138****8000";
    private static final String FALLBACK = SensitiveWordProperties.DEFAULT_BLOCKED_REPLY;

    /** 固定文本的假模型。 */
    private static final class ScriptedModel implements Model {

        private final String text;

        private ScriptedModel(String text) {
            this.text = text;
        }

        @Override
        public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools,
                                         GenerateOptions options) {
            return Flux.just(ChatResponse.builder()
                    .content(List.of(TextBlock.builder().text(text).build()))
                    .build());
        }

        @Override
        public String getModelName() {
            return "scripted";
        }
    }

    /** 逐字吐 delta 的模型 —— 逼出「敏感词被切在多个 delta 里」这个真实场景。 */
    private static final class DripModel implements Model {

        private final String text;

        private DripModel(String text) {
            this.text = text;
        }

        @Override
        public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools,
                                         GenerateOptions options) {
            return Flux.fromIterable(text.chars()
                    .mapToObj(c -> (char) c)
                    .map(c -> ChatResponse.builder()
                            .content(List.of(TextBlock.builder().text(String.valueOf(c)).build()))
                            .build())
                    .toList());
        }

        @Override
        public String getModelName() {
            return "drip";
        }
    }

    private static MvpGovernanceAssembler governance() {
        return MvpTestFixtures.governance(MvpTestFixtures.props(), GuardProperties.defaults(),
                new SensitiveWordProperties(Boolean.TRUE,
                        List.of(BLOCK_WORD), List.of(MASK_WORD), null));
    }

    private static ReActAgent agent(MvpGovernanceAssembler governance, Model model) {
        ReActAgent.Builder builder = ReActAgent.builder()
                .name("sensitive-chain")
                .sysPrompt("你是客服助手")
                .model(model)
                .maxIters(1);
        governance.applyTo(builder);
        return builder.build();
    }

    private static RuntimeContext ctx() {
        return RuntimeContext.builder().userId("u1").sessionId("u1-s").build();
    }

    private static String joined(List<AgentEvent> events) {
        StringBuilder sb = new StringBuilder();
        for (AgentEvent event : events) {
            if (event instanceof TextBlockDeltaEvent d) {
                sb.append(d.getDelta());
            }
        }
        return sb.toString();
    }

    @Test
    @DisplayName("站55-30：走完整装配链，命中 BLOCK 的答复被整条替换")
    void blockedReplyIsReplacedThroughRealChain() {
        MvpGovernanceAssembler governance = governance();
        ReActAgent agent = agent(governance,
                new ScriptedModel("可以帮您" + BLOCK_WORD + "，请提供抬头。"));

        Msg reply = agent.call("帮我开票", ctx()).block();

        assertNotNull(reply, "应当拿到答复");
        assertEquals(FALLBACK, reply.getTextContent(), "命中 BLOCK 档 ⇒ 整条替换为兜底话术");
        assertFalse(reply.getTextContent().contains(BLOCK_WORD), "命中词不得以明文出网");
    }

    @Test
    @DisplayName("站55-31：审计留痕里记的是【拦下之后】的版本（顺序 126 在 150 之内）")
    void auditTrailHoldsTheFilteredVersion() {
        MvpGovernanceAssembler governance = governance();
        ReActAgent agent = agent(governance,
                new ScriptedModel("可以帮您" + BLOCK_WORD + "。"));

        agent.call("帮我开票", ctx()).block();

        List<String> audited = governance.auditTrail().audited();
        assertFalse(audited.isEmpty(), "审计应当留痕");
        for (String line : audited) {
            assertFalse(line.contains(BLOCK_WORD),
                    "审计留痕里不能躺着违规原文（顺序排反了）：" + line);
        }
        assertEquals(FALLBACK, audited.get(audited.size() - 1), "留痕的应是拦下后的版本");
    }

    @Test
    @DisplayName("站55-32：流式链级 —— 敏感词被逐字切开也不得出网明文")
    void streamingDoesNotLeakSplitWord() {
        MvpGovernanceAssembler governance = governance();
        ReActAgent agent = agent(governance,
                new DripModel("好的，请" + MASK_WORD + "联系我。"));

        List<AgentEvent> events = agent.streamEvents("怎么联系你", ctx()).collectList().block();

        assertNotNull(events, "应当拿到事件流");
        String streamed = joined(events);
        assertFalse(streamed.contains(MASK_WORD), "跨片漏词，实际输出: " + streamed);
        assertTrue(streamed.contains("好的，请"), "正文其余部分必须一字不动，实际输出: " + streamed);
    }

    @Test
    @DisplayName("站55-33：与脱敏件共存 —— PII 被打码、敏感词也被打码，两件事都生效")
    void coexistsWithRedaction() {
        MvpGovernanceAssembler governance = governance();
        ReActAgent agent = agent(governance,
                new ScriptedModel("您的手机号 " + PHONE + " 已登记，请" + MASK_WORD + "联系我。"));

        Msg reply = agent.call("查询", ctx()).block();

        assertNotNull(reply);
        String text = reply.getTextContent();
        assertFalse(text.contains(PHONE), "手机号不得明文出网，实际: " + text);
        assertTrue(text.contains(MASKED_PHONE), "手机号应被打码，实际: " + text);
        assertFalse(text.contains(MASK_WORD), "敏感词不得明文出网，实际: " + text);
        assertTrue(text.contains("请***联系我"), "敏感词应被逐字打码，实际: " + text);
    }
}
