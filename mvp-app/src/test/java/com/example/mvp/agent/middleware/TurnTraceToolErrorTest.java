package com.example.mvp.agent.middleware;

import com.example.mvp.core.entity.ToolCallTraceDO;
import com.example.mvp.core.mapper.ToolCallTraceMapper;
import com.example.mvp.core.mapper.TurnTraceMapper;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.message.GenerateReason;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.middleware.ActingInput;
import io.agentscope.core.middleware.ModelCallInput;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.example.mvp.core.trace.JdbcTurnTraceSink;
import com.example.mvp.core.trace.TurnTraceCollector;
import com.example.mvp.core.trace.TurnTraceSink;

/**
 * ★ 站 85：<b>工具失败的原因要能落库</b>。
 *
 * <p>★ <b>它补的是哪个洞</b>：框架的 {@code ToolResultEndEvent} <b>只有状态、没有错误正文</b>
 * ⇒ 之前 {@code cs_tool_call_trace.error} 这一列<b>永远是空的</b>
 * ⇒ 「工具报错了」看得见，<b>「为什么报错」看不见</b>。
 * 站 85 真机上商品域工具全线报错，排查只能从「用户看到的答复」一路挖到 DAO 层。</p>
 *
 * <p>⇒ 错误正文其实就在<b>下一轮模型输入的消息</b>里（{@code ToolResultBlock} 的 output），
 * 这一站把它取出来喂进采集器 ⇒ 落库时就有话可说了。</p>
 */
class TurnTraceToolErrorTest {

    /** 捕获落库内容的假 sink。 */
    static final class CapturingSink implements TurnTraceSink {
        TurnTraceCollector collector;

        @Override
        public void save(TurnTraceCollector c) {
            this.collector = c;
        }
    }

    private static RuntimeContext ctx() {
        return RuntimeContext.builder().userId("u1").sessionId("s1").build();
    }

    private static Msg toolResultMsg(String toolCallId, String toolName, String errorText,
                                     ToolResultState state) {
        return Msg.builder().role(MsgRole.TOOL)
                .content(List.of(new ToolResultBlock(toolCallId, toolName,
                        List.of(TextBlock.builder().text(errorText).build()), Map.of(), state)))
                .build();
    }

    /** 跑一轮：工具失败 → 下一轮模型输入里带着失败结果 → 落库。 */
    private static TurnTraceCollector runOneTurn(String toolCallId, String toolName,
                                                  String errorText, ToolResultState state) {
        TurnTraceMiddleware middleware = new TurnTraceMiddleware();
        CapturingSink sink = new CapturingSink();
        middleware.setSink(sink);
        RuntimeContext ctx = ctx();

        middleware.onAgent(null, ctx, new AgentInput(List.of(
                        Msg.builder().role(MsgRole.USER).textContent("P1001 有货吗").build())),
                input -> {
                    middleware.onActing(null, ctx, new ActingInput(List.of(new ToolUseBlock(
                                    toolCallId, toolName, Map.of()))),
                            ai -> Flux.just(new ToolResultEndEvent(
                                    "r1", toolCallId, toolName, state)))
                            .blockLast();
                    // ★ 下一轮模型输入：工具结果块（失败时带错误正文）
                    middleware.onModelCall(null, ctx, new ModelCallInput(
                            List.of(toolResultMsg(toolCallId, toolName, errorText, state)),
                            List.of(), null, null), mi -> Flux.empty()).blockLast();
                    return Flux.just(new AgentResultEvent(
                            Msg.builder().role(MsgRole.ASSISTANT).textContent("抱歉，暂时查不到。").build()
                                    .withGenerateReason(GenerateReason.MODEL_STOP)));
                }).blockLast();
        return sink.collector;
    }

    @Test
    @DisplayName("★ 站85-04：★ 工具失败的原因能被捞出来（否则 error 列永远是空的）")
    void toolErrorReasonIsCaptured() {
        TurnTraceCollector collector = runOneTurn("c1", "check_stock",
                "column \"user_id\" does not exist", ToolResultState.ERROR);

        assertNotNull(collector, "★ 落库必须发生");
        assertEquals(1, collector.toolCalls().size());
        TurnTraceCollector.ToolCall call = collector.toolCalls().get(0);
        assertEquals("ERROR", call.status, "★ 状态要记成 ERROR");
        assertNotNull(call.error, "★ ★ 错误原因不能是空的（这是站 85 要修的那个洞）");
        assertTrue(call.error.contains("user_id"),
                "★ 错误正文要真的落进去：" + call.error);
    }

    @Test
    @DisplayName("★ 站85-05：★ 正常结果不许写进 error 列（别把正常输出当错误）")
    void successResultDoesNotFillErrorColumn() {
        TurnTraceCollector collector = runOneTurn("c2", "query_product",
                "P1001 降噪蓝牙耳机 Pro，库存 12 件", ToolResultState.SUCCESS);

        TurnTraceCollector.ToolCall call = collector.toolCalls().get(0);
        assertEquals("SUCCESS", call.status);
        assertNull(call.error, "★ 成功的结果不是错误，error 列必须为空：" + call.error);
    }

    @Test
    @DisplayName("★ 站85-06：★ 对不上调用 id 时不许凭空补记（没发生过的事不能写成发生过）")
    void unknownToolCallIdIsNotFabricated() {
        TurnTraceCollector collector = runOneTurn("c3", "query_product",
                "column \"user_id\" does not exist", ToolResultState.ERROR);
        assertEquals(1, collector.toolCalls().size());

        TurnTraceCollector fresh = new TurnTraceCollector("t", "s", "u", "tr");
        fresh.onToolError("never-registered", "boom");
        assertTrue(fresh.toolCalls().isEmpty(),
                "★ 对不上调用记录时不能造一条出来：" + fresh.toolCalls().size());
    }

    @Test
    @DisplayName("★ 站85-07：★ 超长的错误正文要截断（error 列是 varchar(256)）")
    void longErrorIsTruncated() {
        String longError = "x".repeat(1000);
        TurnTraceCollector collector = new TurnTraceCollector("t", "s", "u", "tr");
        collector.onToolCall("c9", "query_product", "k(len=1)");
        collector.onToolError("c9", longError);

        TurnTraceCollector.ToolCall call = collector.toolCalls().get(0);
        assertTrue(call.error.length() <= 241,
                "★ 截断后不能超过列宽（含省略号）：" + call.error.length());
    }

    @Test
    @DisplayName("★ 站85-08：★ 落库口真的把 error 写进 cs_tool_call_trace 的 error 列")
    void sinkWritesErrorColumn() {
        TurnTraceMapper turnMapper = Mockito.mock(TurnTraceMapper.class);
        ToolCallTraceMapper toolCallMapper = Mockito.mock(ToolCallTraceMapper.class);
        JdbcTurnTraceSink sink = new JdbcTurnTraceSink(turnMapper, toolCallMapper);

        TurnTraceCollector collector = new TurnTraceCollector("turn-1", "s1", "u1", "trace-1");
        collector.onToolCall("c1", "query_product", "productNo(len=5)");
        collector.onToolResult("c1", "ERROR", null);
        collector.onToolError("c1", "column \"user_id\" does not exist");
        collector.onAnswer("抱歉。", "MODEL_STOP");

        sink.save(collector);

        ArgumentCaptor<ToolCallTraceDO> captor = ArgumentCaptor.forClass(ToolCallTraceDO.class);
        Mockito.verify(toolCallMapper).insertCall(captor.capture());
        ToolCallTraceDO row = captor.getValue();
        assertNotNull(row.getError(), "★ ★ 落库这一列不能是空的");
        assertTrue(row.getError().contains("user_id"), "★ 错误正文要落进去：" + row.getError());
    }
}
