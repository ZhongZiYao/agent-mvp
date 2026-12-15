package com.example.mvp.agent.middleware;

import com.example.mvp.agent.MvpAgentFactory;
import com.example.mvp.agent.MvpGovernanceAssembler;
import com.example.mvp.agent.MvpTestFixtures;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import io.agentscope.core.tool.Toolkit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 54：<b>装配链级</b>验证 —— 工具结果事件真的能到达引用件。
 *
 * <p>单元测试直接驱动中间件，证明的是「逻辑对」；
 * 本测试走完整装配链（{@code MvpGovernanceAssembler.applyTo} + 真 Toolkit + 假模型），
 * 证明的是「<b>接线也对</b>」——
 * 框架在工具执行时发出的 {@code ToolResultTextDeltaEvent} /
 * {@code ToolResultEndEvent} 确实被引用件采集到了。</p>
 *
 * <p>★ 站 58 改口径：出处<b>不再进答复正文</b>（只落 {@code answer_evidence} 列），
 * 所以这里断言「答复里没有来源块、证据里有来源」。</p>
 */
class KnowledgeCitationChainTest {

    /** 工具输出（真机形状：{@code search_policy} 的格式化结果）。 */
    private static final String POLICY_TEXT =
            "检索到 1 条平台政策：\n"
            + "- 【退款到账时间】退款审核通过后一般 3 个工作日内原路退回。（来源：退款政策.md，分类：退款，相似度 0.86，命中：向量）";

    /** 假工具：返回带来源标注的政策原文。 */
    public static class FakePolicyTool {

        @Tool(name = "search_policy", description = "检索平台售后政策原文")
        public String searchPolicy(@ToolParam(name = "query", description = "用户的问题") String query) {
            return POLICY_TEXT;
        }
    }

    /** 假模型：第一轮调工具，第二轮给答复。 */
    private static final class ToolCallingModel implements Model {

        private final AtomicInteger calls = new AtomicInteger();

        @Override
        public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools,
                                         GenerateOptions options) {
            if (calls.incrementAndGet() == 1) {
                return Flux.just(ChatResponse.builder()
                        .content(List.of(ToolUseBlock.builder()
                                .id("call_1")
                                .name("search_policy")
                                .input(Map.of("query", "退款多久到账"))
                                .build()))
                        .build());
            }
            return Flux.just(ChatResponse.builder()
                    .content(List.of(TextBlock.builder()
                            .text("退款审核通过后一般 3 个工作日内原路退回。").build()))
                    .build());
        }

        @Override
        public String getModelName() {
            return "tool-calling";
        }
    }

    @Test
    @DisplayName("站54-10：走完整装配链，答复末尾出现本轮召回的来源")
    void citationAppearsThroughRealChain() {
        MvpGovernanceAssembler governance = MvpTestFixtures.governance(MvpTestFixtures.props());

        Toolkit toolkit = new Toolkit();
        toolkit.registerTool(new FakePolicyTool());

        ReActAgent.Builder builder = ReActAgent.builder()
                .name("cite")
                .sysPrompt("你是客服助手")
                .model(new ToolCallingModel())
                .toolkit(toolkit)
                .maxIters(3);
        governance.applyTo(builder);
        ReActAgent agent = builder.build();

        RuntimeContext context = RuntimeContext.builder().userId("u1").sessionId("u1-s").build();
        Msg reply = agent.call("退款多久到账？", context).block();

        assertNotNull(reply, "应当拿到答复");
        String text = reply.getTextContent();
        // ★ 站 58：出处不进答复正文（只落 answer_evidence 列）
        assertFalse(text.contains("参考来源"), "答复里不应有来源块：" + text);
        assertFalse(text.contains("退款政策.md"), "答复里不应有来源文件路径：" + text);
        String evidence = context.get(KnowledgeCitationMiddleware.EVIDENCE_KEY, String.class);
        assertNotNull(evidence, "证据载荷应写进 RuntimeContext");
        assertTrue(evidence.contains("退款到账时间"), "证据里应含召回片段标题：" + evidence);
        assertTrue(evidence.contains("退款政策.md"), "证据里应含来源文件：" + evidence);
    }
}
