package com.example.mvp.agent.middleware;

import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.middleware.ReasoningInput;
import io.agentscope.core.model.ToolSchema;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ★ 站 51：工具结果 PII 整形（喂给模型的那份里不夹手机号）。
 */
class ToolResultMaskingMiddlewareTest {

    private static Msg toolResultMsg(String body) {
        ToolResultBlock result = new ToolResultBlock("r1", "query_order_status",
                List.<ContentBlock>of(TextBlock.builder().text(body).build()));
        return Msg.builder().role(MsgRole.TOOL).content(List.<ContentBlock>of(result)).build();
    }

    private static ReasoningInput input(Msg msg) {
        return new ReasoningInput(List.of(msg),
                List.of(ToolSchema.builder().name("query_order_status").description("d").build()),
                null);
    }


    /** 工具结果块里的文本（Msg.getTextContent() 不含工具结果，要从块里取）。 */
    private static String toolText(ReasoningInput in) {
        List<ToolResultBlock> results = in.messages().get(0).getContentBlocks(ToolResultBlock.class);
        StringBuilder sb = new StringBuilder();
        for (ToolResultBlock result : results) {
            for (ContentBlock block : result.getOutput()) {
                if (block instanceof TextBlock text) {
                    sb.append(text.getText());
                }
            }
        }
        return sb.toString();
    }

    /** 跑一次 onReasoning，把中间件交给下游的（改写后的）推理输入抓出来。 */
    private static ReasoningInput run(ToolResultMaskingMiddleware mw, ReasoningInput in) {
        AtomicReference<ReasoningInput> captured = new AtomicReference<>();
        mw.onReasoning(null, null, in, ri -> {
            captured.set(ri);
            return Flux.empty();
        }).blockLast();
        return captured.get();
    }

    @Test
    @DisplayName("站51-01：工具结果里的手机号被掩码，且掩码后长度不变")
    void masksMobileInToolResult() {
        ToolResultMaskingMiddleware mw = new ToolResultMaskingMiddleware();
        ReasoningInput out = run(mw, input(toolResultMsg("收货人张伟，手机 13800138000，已发货")));

        assertNotNull(out, "应当产出改写后的推理输入");
        String text = toolText(out);
        assertTrue(!text.contains("13800138000"), "手机号不应原样出现：" + text);
        assertTrue(text.contains("138****8000"), "应掩成前三后四：" + text);
        assertEquals(1, mw.maskedResults(), "被整形的工具结果条数应为 1");
    }

    @Test
    @DisplayName("站51-02：没有 PII 时原样放行（不制造无谓的对象替换）")
    void passesThroughWhenNoPii() {
        ToolResultMaskingMiddleware mw = new ToolResultMaskingMiddleware();
        ReasoningInput out = run(mw, input(toolResultMsg("订单 SO202612150001 已发货，金额 299.00")));

        assertNotNull(out);
        assertEquals("订单 SO202612150001 已发货，金额 299.00", toolText(out));
        assertEquals(0, mw.maskedResults());
    }

    @Test
    @DisplayName("站51-03：只处理工具结果，用户/助手消息里的文本不动")
    void onlyTouchesToolResults() {
        ToolResultMaskingMiddleware mw = new ToolResultMaskingMiddleware();
        Msg user = Msg.builder().role(MsgRole.USER)
                .content(List.<ContentBlock>of(TextBlock.builder().text("我的手机号是 13800138000").build()))
                .build();
        ReasoningInput in = new ReasoningInput(List.of(user),
                List.of(ToolSchema.builder().name("query_order_status").description("d").build()), null);
        ReasoningInput out = run(mw, in);

        assertNotNull(out);
        assertEquals("我的手机号是 13800138000", out.messages().get(0).getTextContent(),
                "非工具结果的消息不应被改写");
    }
}
