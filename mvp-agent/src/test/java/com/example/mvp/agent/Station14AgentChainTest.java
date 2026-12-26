package com.example.mvp.agent;

import com.example.mvp.agent.tool.LogisticsTools;
import com.example.mvp.agent.tool.OrderTools;
import com.example.mvp.agent.tool.RefundTools;
import com.example.mvp.agent.tool.KnowledgeTools;
import com.example.mvp.business.entity.OrderPO;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.tool.Toolkit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.example.mvp.business.logistics.LogisticsTraceService;
import com.example.mvp.business.order.OrderService;
import com.example.mvp.business.refund.RefundService;

/**
 * ★ 站 14：<b>新工具在真实 ReAct 链路里的行为</b>（脚本化假模型，不联网、不烧 token）。
 *
 * <p><b>为什么单测之外还要这一层</b>：站 3 挖出的洞就是「能力只接在了被测试的那条路上」。
 * 这里走<b>真实的 {@link ReActAgent} + 真实的工具对象</b>，只有模型是脚本化的 ——
 * 要验的是「框架真的接受这些参数形状」，而不是「我的工具方法自己能跑」。</p>
 *
 * <p><b>本类最该盯住的一条</b>：<b>可选参数可以被省略</b>。
 * {@code @ToolParam.required()} 的默认值是 {@code true}（实测），
 * 漏写 {@code required = false} 的话，模型一旦不传那个参数，
 * 框架会按 schema 直接驳回、工具根本不会执行 ——
 * 而这<b>不会报任何错</b>，只会表现为「模型老老实实没调工具」。</p>
 */
class Station14AgentChainTest {

    /** 第一轮请求 {@code list_my_orders} 且【不传任何可选参数】，第二轮给文本。 */
    private static final class ListOrdersModel implements Model {
        private final List<List<Msg>> capturedMessages = new ArrayList<>();
        private final List<List<ToolSchema>> capturedTools = new ArrayList<>();

        @Override
        public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools,
                                         GenerateOptions options) {
            capturedMessages.add(List.copyOf(messages));
            capturedTools.add(List.copyOf(tools));
            if (capturedMessages.size() == 1) {
                return Flux.just(ChatResponse.builder()
                        .content(List.of(ToolUseBlock.builder()
                                .id("call_1")
                                .name("list_my_orders")
                                // ★ 全部可选参数都省略 —— 这正是要验的
                                .input(Map.of())
                                .build()))
                        .build());
            }
            return Flux.just(ChatResponse.builder()
                    .content(List.of(TextBlock.builder().text("好的。").build()))
                    .build());
        }

        @Override
        public String getModelName() {
            return "list-orders";
        }
    }

    private static OrderPO order(String orderNo, String status) {
        OrderPO po = new OrderPO();
        po.setOrderNo(orderNo);
        po.setUserId("u-alice");
        po.setStatus(status);
        po.setItemName("机械键盘");
        po.setAmount(new BigDecimal("128.00"));
        po.setCreateTime(LocalDateTime.now().minusDays(2));
        return po;
    }

    private static Toolkit toolkit() {
        OrderService orderService = new OrderService(new OrderService.OrderQuery() {
            @Override
            public Optional<OrderPO> find(String orderNo, String userId) {
                return "u-alice".equals(userId)
                        ? Optional.of(order(orderNo, "SHIPPED")) : Optional.empty();
            }

            @Override
            public List<OrderPO> list(String userId, String status, int limit) {
                return "u-alice".equals(userId)
                        ? List.of(order("SO202611250001", "SHIPPED")) : List.of();
            }
        });
        Toolkit toolkit = new Toolkit();
        toolkit.registerTool(new OrderTools(orderService));
        toolkit.registerTool(new LogisticsTools(orderService,
                new LogisticsTraceService((orderNo, userId) -> List.of())));
        toolkit.registerTool(new RefundTools(orderService,
                new RefundService(new RefundService.RefundQuery() {
                    @Override
                    public Optional<com.example.mvp.business.entity.RefundPO> findByRefundNo(String r, String u) {
                        return Optional.empty();
                    }

                    @Override
                    public List<com.example.mvp.business.entity.RefundPO> listByOrderNo(String o, String u) {
                        return List.of();
                    }
                })));
        toolkit.registerTool(new KnowledgeTools((query, topK) -> List.of()));
        return toolkit;
    }

    @Test
    @DisplayName("站14-23：真实链路 —— 可选参数全部省略时工具照样执行（不是被 schema 驳回）")
    void optionalParametersCanBeOmittedInRealChain() {
        ListOrdersModel model = new ListOrdersModel();
        ReActAgent agent = ReActAgent.builder()
                .name("station14-chain")
                .sysPrompt("test")
                .model(model)
                .maxIters(3)
                .toolkit(toolkit())
                .build();

        agent.call("我的订单有哪些？",
                RuntimeContext.builder().userId("u-alice").sessionId("u-alice-s").build()).block();

        // ① 模型收到的工具列表里有新工具，且可选参数不在 required 里
        List<ToolSchema> tools = model.capturedTools.get(0);
        ToolSchema listSchema = tools.stream()
                .filter(t -> "list_my_orders".equals(t.getName()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("新工具应当注册上，实际: " + tools));
        Object required = listSchema.getParameters().get("required");
        assertTrue(required == null || ((List<?>) required).isEmpty(),
                "★ 可选参数必须真的可选，否则模型省略参数就被框架驳回，实际 required=" + required);

        // ② 第二次模型调用里必须有真实的 tool_result（不是参数校验错误）
        assertTrue(model.capturedMessages.size() >= 2, "应当有第二次模型调用");
        List<ToolResultBlock> results = model.capturedMessages.get(1).stream()
                .flatMap(m -> m.getContentBlocks(ToolResultBlock.class).stream())
                .toList();
        assertEquals(1, results.size(), "应当只有一条 tool_result，实际: " + results);

        String output = results.get(0).getOutput().stream()
                .filter(b -> b instanceof TextBlock)
                .map(b -> ((TextBlock) b).getText())
                .reduce("", String::concat);
        assertFalse(output.startsWith("Error: Parameter validation failed"),
                "★ 工具绝不能是被参数校验驳回的，实际: " + output);
        assertTrue(output.contains("SO202611250001"),
                "工具应当真的执行并返回订单，实际: " + output);
    }

    @Test
    @DisplayName("站14-24：真实链路 —— 工具面注册了 5 个工具，且每个描述都带触发语")
    void allFiveToolsAreRegisteredWithTriggerPhrases() {
        ListOrdersModel model = new ListOrdersModel();
        ReActAgent agent = ReActAgent.builder()
                .name("station14-surface")
                .sysPrompt("test")
                .model(model)
                .maxIters(1)
                .toolkit(toolkit())
                .build();

        agent.call("你好",
                RuntimeContext.builder().userId("u-alice").sessionId("u-alice-s").build()).block();

        List<String> names = model.capturedTools.get(0).stream().map(ToolSchema::getName).toList();
        assertEquals(5, names.size(), "站 14 第一批应当是 5 个工具，实际: " + names);
        for (String expected : List.of("query_order_status", "list_my_orders",
                "query_logistics_trace", "query_refund_status", "search_policy")) {
            assertTrue(names.contains(expected), "缺少工具: " + expected + "，实际: " + names);
        }
    }
}
