package com.example.mvp.agent.middleware;

import com.example.mvp.agent.MvpGovernanceAssembler;
import com.example.mvp.agent.MvpTestFixtures;
import com.example.mvp.agent.config.GuardProperties;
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
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import io.agentscope.core.tool.Toolkit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 57：<b>装配链级</b>验证 —— 自我纠错在真实链路上真的生效。
 *
 * <p>单件测试证明「这段逻辑对」；本测试走完整装配链
 * （{@code MvpGovernanceAssembler.applyTo} + 真 Toolkit + 假模型），证明「<b>接线也对</b>」：
 * 框架把工具结果放进上下文 ⇒ 本件能取到证据 ⇒ 判定成立 ⇒ 纠正说明真的到了用户那边。</p>
 */
class SelfCorrectionChainTest {

    /** 假工具：返回订单的真实状态。 */
    public static class FakeOrderTool {

        private final String status;

        FakeOrderTool(String status) {
            this.status = status;
        }

        @Tool(name = "query_order_status", description = "查询订单的当前状态")
        public String queryOrderStatus(@ToolParam(name = "order_no", description = "订单号") String orderNo) {
            return "订单 " + orderNo + "：当前状态：" + status + "；商品：无线鼠标；金额：89.50 元";
        }
    }

    /** 假模型：第一轮调工具，第二轮给答复（答复内容由测试指定）。 */
    private static final class ToolCallingModel implements Model {

        private final String answer;
        private final AtomicInteger calls = new AtomicInteger();

        ToolCallingModel(String answer) {
            this.answer = answer;
        }

        @Override
        public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools,
                                         GenerateOptions options) {
            if (calls.incrementAndGet() == 1) {
                return Flux.just(ChatResponse.builder()
                        .content(List.of(io.agentscope.core.message.ToolUseBlock.builder()
                                .id("call_1")
                                .name("query_order_status")
                                .input(Map.of("order_no", "SO2026120894433702"))
                                .build()))
                        .build());
            }
            return Flux.just(ChatResponse.builder()
                    .content(List.of(TextBlock.builder().text(answer).build()))
                    .build());
        }

        @Override
        public String getModelName() {
            return "tool-calling";
        }
    }

    private static ReActAgent agent(String status, String answer) {
        MvpGovernanceAssembler governance = MvpTestFixtures.governance(
                MvpTestFixtures.props(), GuardProperties.defaults());
        Toolkit toolkit = new Toolkit();
        toolkit.registerTool(new FakeOrderTool(status));
        ReActAgent.Builder builder = ReActAgent.builder()
                .name("self-correction-chain")
                .sysPrompt("你是电商平台的智能客服助手")
                .model(new ToolCallingModel(answer))
                .toolkit(toolkit)
                .maxIters(3);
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
    @DisplayName("站57-20：走完整装配链 —— 模型说「已发货」而工具说「等待仓库发货」⇒ 追加纠正说明")
    void unsupportedClaimIsCorrectedThroughRealChain() {
        ReActAgent agent = agent("已付款，等待仓库发货", "您的订单已发货，明天就能收到。");

        Msg reply = agent.call("我的订单 SO2026120894433702 到哪了？", ctx()).block();

        assertNotNull(reply, "应当拿到答复");
        String text = reply.getTextContent();
        assertTrue(text.contains("已发货"), "模型原话保留：" + text);
        assertTrue(text.contains("更正"), "应追加纠正说明：" + text);
        assertTrue(text.contains("本平台不代为发货"), "纠正要说清平台不做什么：" + text);
    }

    @Test
    @DisplayName("站57-21：工具结果确实说「已发货」⇒ 不纠正（转述真实状态不是编造）")
    void supportedClaimIsNotCorrected() {
        ReActAgent agent = agent("已发货", "您的订单已发货，预计明天送达。");

        Msg reply = agent.call("我的订单 SO2026120894433701 到哪了？", ctx()).block();

        assertNotNull(reply);
        String text = reply.getTextContent();
        assertFalse(text.contains("更正"), "有据的转述不该被纠正：" + text);
        assertTrue(text.contains("已发货"));
    }

    @Test
    @DisplayName("站57-22：流式链级 —— 纠正说明也进流式正文，且与最终答复一致")
    void streamingAlsoGetsTheCorrection() {
        ReActAgent agent = agent("已付款，等待仓库发货", "您的订单已发货，明天就能收到。");

        List<AgentEvent> events = agent.streamEvents("我的订单 SO2026120894433702 到哪了？", ctx())
                .collectList().block();

        assertNotNull(events, "应当拿到事件流");
        String streamed = joined(events);
        assertTrue(streamed.contains("更正"), "流式正文里也要有纠正说明：" + streamed);
        assertFalse(streamed.contains("您的订单已发货，明天就能收到。\n\n"),
                "不应出现重复的正文（纠正只补一次）：" + streamed);
    }
}
