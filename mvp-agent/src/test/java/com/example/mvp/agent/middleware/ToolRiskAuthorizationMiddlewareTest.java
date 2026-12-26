package com.example.mvp.agent.middleware;

import com.example.mvp.agent.tool.ToolRisk;
import com.example.mvp.agent.tool.ToolRiskRegistry;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.middleware.ReasoningInput;
import io.agentscope.core.model.ToolSchema;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 51：工具风险分级授权。
 */
class ToolRiskAuthorizationMiddlewareTest {

    private static ReasoningInput input(String... toolNames) {
        List<ToolSchema> tools = new ArrayList<>();
        for (String name : toolNames) {
            tools.add(ToolSchema.builder().name(name).description("d").build());
        }
        return new ReasoningInput(List.of(), tools, null);
    }

    private static ReasoningInput run(ToolRiskAuthorizationMiddleware mw, RuntimeContext ctx, ReasoningInput in) {
        AtomicReference<ReasoningInput> captured = new AtomicReference<>();
        mw.onReasoning(null, ctx, in, ri -> {
            captured.set(ri);
            return Flux.empty();
        }).blockLast();
        return captured.get();
    }

    @Test
    @DisplayName("站51-08：需人工确认的工具本轮不暴露给模型")
    void humanGatedToolIsWithheld() {
        ToolRiskAuthorizationMiddleware mw = new ToolRiskAuthorizationMiddleware();
        ReasoningInput out = run(mw, null, input("query_order_status", "cancel_order", "transfer_to_human"));

        assertNotNull(out);
        List<String> names = out.tools().stream().map(ToolSchema::getName).toList();
        assertFalse(names.contains("cancel_order"), "需人工的工具不应暴露：" + names);
        assertTrue(names.contains("query_order_status"), "只读工具应保留：" + names);
        assertTrue(names.contains("transfer_to_human"), "转人工必须保留（它是替代路径）：" + names);
    }

    @Test
    @DisplayName("站51-09：系统提示说明这类操作要走人工")
    void explainsHandoffInSystemPrompt() {
        ToolRiskAuthorizationMiddleware mw = new ToolRiskAuthorizationMiddleware();
        RuntimeContext ctx = RuntimeContext.builder().userId("u-1").sessionId("s-1").build();
        run(mw, ctx, input("cancel_order"));

        String prompt = mw.onSystemPrompt(null, ctx, "你是客服助手").block();
        assertTrue(prompt.contains("cancel_order"), "应点名被门控的工具：" + prompt);
        assertTrue(prompt.contains("transfer_to_human"), "应指示改用转人工：" + prompt);
    }

    @Test
    @DisplayName("站51-10：关掉开关后需人工的工具照常暴露（用于演示真执行）")
    void canBeDisabled() {
        ToolRiskAuthorizationMiddleware mw = new ToolRiskAuthorizationMiddleware(false);
        ReasoningInput out = run(mw, null, input("cancel_order"));

        assertNotNull(out);
        assertEquals(1, out.tools().size(), "关掉后不应剔除工具");
    }

    @Test
    @DisplayName("站51-11：风险登记表的分级符合预期")
    void registryLevels() {
        assertEquals(ToolRisk.READ, ToolRiskRegistry.of("query_order_status"));
        assertEquals(ToolRisk.WRITE_DRAFT, ToolRiskRegistry.of("submit_refund_request"));
        assertEquals(ToolRisk.WRITE_COMMIT, ToolRiskRegistry.of("modify_address"));
        assertEquals(ToolRisk.NEEDS_HUMAN, ToolRiskRegistry.of("cancel_order"));
        assertEquals(ToolRisk.WRITE_COMMIT, ToolRiskRegistry.of("never_registered_tool"),
                "未登记的工具按保守档处理（放行但强留痕），而不是静默消失");
    }
}
